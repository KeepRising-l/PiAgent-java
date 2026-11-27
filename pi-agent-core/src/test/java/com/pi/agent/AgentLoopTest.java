package com.pi.agent;

import com.pi.agent.loop.AgentHooks;
import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.agent.model.ToolExecutionMode;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.ai.stream.CancellationToken;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentLoopTest {

    private static final Model TEST_MODEL = Model.openAiCompatible("mock-model", "mock", "http://localhost");

    private static Message.AssistantMessage assistantToolCalls(List<ContentBlock.ToolCall> calls, StopReason reason) {
        return new Message.AssistantMessage(
                new ArrayList<>(calls), "openai-completions", "mock", "mock-model",
                Usage.ZERO, reason, null, System.currentTimeMillis(), null
        );
    }

    private static Message.AssistantMessage assistantText(String text) {
        return new Message.AssistantMessage(
                List.of(new ContentBlock.TextContent(text)), "openai-completions", "mock", "mock-model",
                Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
        );
    }

    @Test
    void parallelToolExecutionPreservesSourceOrderAndBlockedToolEmitsErrorResult() {
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantToolCalls(List.of(
                        new ContentBlock.ToolCall("c1", "slow_echo", Map.of("v", "first")),
                        new ContentBlock.ToolCall("c2", "dangerous", Map.of("cmd", "rm -rf")),
                        new ContentBlock.ToolCall("c3", "fast_echo", Map.of("v", "third"))
                ), StopReason.TOOL_USE))
                .enqueueResponse(assistantText("done"));

        Agent agent = new Agent(TEST_MODEL, faux);
        agent.setToolExecutionMode(ToolExecutionMode.PARALLEL);
        agent.setTools(List.of(
                simpleTool("slow_echo", args -> {
                    Thread.sleep(60);
                    return AgentToolResult.text("slow:" + args.get("v"));
                }),
                simpleTool("dangerous", args -> AgentToolResult.text("should not run")),
                simpleTool("fast_echo", args -> AgentToolResult.text("fast:" + args.get("v")))
        ));
        agent.setBeforeToolCall(ctx -> "dangerous".equals(ctx.toolCall().name())
                ? AgentHooks.BeforeToolCallResult.block("blocked by policy")
                : AgentHooks.BeforeToolCallResult.allow());

        List<AgentMessage> produced = agent.prompt("run tools").join();
        List<Message.ToolResultMessage> toolResults = produced.stream()
                .filter(m -> m instanceof AgentMessage.LlmMessage)
                .map(m -> ((AgentMessage.LlmMessage) m).message())
                .filter(m -> m instanceof Message.ToolResultMessage)
                .map(m -> (Message.ToolResultMessage) m)
                .toList();

        assertEquals(3, toolResults.size());
        assertEquals("c1", toolResults.get(0).toolCallId());
        assertEquals("slow:first", toolResults.get(0).textContent());
        assertFalse(toolResults.get(0).isError());

        assertEquals("c2", toolResults.get(1).toolCallId());
        assertEquals("blocked by policy", toolResults.get(1).textContent());
        assertTrue(toolResults.get(1).isError());

        assertEquals("c3", toolResults.get(2).toolCallId());
        assertEquals("fast:third", toolResults.get(2).textContent());
        assertFalse(toolResults.get(2).isError());
    }

    @Test
    void truncatedAssistantMessageFailsToolCallsWithoutExecuting() {
        AtomicBoolean executed = new AtomicBoolean(false);
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantToolCalls(List.of(
                        new ContentBlock.ToolCall("c1", "echo", Map.of("v", "partial"))
                ), StopReason.LENGTH))
                .enqueueResponse(assistantText("recovered"));

        Agent agent = new Agent(TEST_MODEL, faux);
        agent.setTools(List.of(simpleTool("echo", args -> {
            executed.set(true);
            return AgentToolResult.text("ran");
        })));

        List<AgentMessage> produced = agent.prompt("go").join();
        assertFalse(executed.get());
        boolean hasErrorResult = produced.stream()
                .filter(m -> m instanceof AgentMessage.LlmMessage)
                .map(m -> ((AgentMessage.LlmMessage) m).message())
                .anyMatch(m -> m instanceof Message.ToolResultMessage tr && tr.isError());
        assertTrue(hasErrorResult);
    }

    @Test
    void steeringInjectsBeforeFollowUpAndFollowUpRunsAtEnd() throws Exception {
        CountDownLatch toolStarted = new CountDownLatch(1);
        CountDownLatch allowToolFinish = new CountDownLatch(1);
        List<String> seenPrompts = new CopyOnWriteArrayList<>();

        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueHandler(ctx -> {
                    seenPrompts.add("turn1");
                    return assistantToolCalls(List.of(new ContentBlock.ToolCall("c1", "waiter", Map.of())), StopReason.TOOL_USE);
                })
                .enqueueHandler(ctx -> {
                    // Should see steering message before follow-up
                    String lastUser = ctx.messages().stream()
                            .filter(m -> m instanceof Message.UserMessage)
                            .map(m -> ((Message.UserMessage) m).textContent())
                            .reduce((a, b) -> b).orElse("");
                    seenPrompts.add("turn2:" + lastUser);
                    return assistantText("handled steer");
                })
                .enqueueHandler(ctx -> {
                    String lastUser = ctx.messages().stream()
                            .filter(m -> m instanceof Message.UserMessage)
                            .map(m -> ((Message.UserMessage) m).textContent())
                            .reduce((a, b) -> b).orElse("");
                    seenPrompts.add("turn3:" + lastUser);
                    return assistantText("handled followup");
                });

        Agent agent = new Agent(TEST_MODEL, faux);
        agent.setTools(List.of(simpleTool("waiter", args -> {
            toolStarted.countDown();
            allowToolFinish.await();
            return AgentToolResult.text("waited");
        })));

        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        agent.subscribe(events::add);

        var future = agent.prompt("start");
        toolStarted.await();
        agent.followUp(AgentMessage.of(Message.UserMessage.text("afterward")));
        agent.steer(AgentMessage.of(Message.UserMessage.text("change course")));
        allowToolFinish.countDown();

        future.join();
        assertEquals(List.of("turn1", "turn2:change course", "turn3:afterward"), seenPrompts);
    }

    @FunctionalInterface
    interface ToolBody {
        AgentToolResult run(Map<String, Object> args) throws Exception;
    }

    private static AgentTool simpleTool(String name, ToolBody body) {
        return new AgentTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return name;
            }

            @Override
            public Map<String, Object> parametersSchema() {
                return Map.of("type", "object", "properties", Map.of());
            }

            @Override
            public AgentToolResult execute(String toolCallId, Map<String, Object> args, CancellationToken signal, Consumer<AgentToolResult> onUpdate) throws Exception {
                return body.run(args);
            }
        };
    }
}
