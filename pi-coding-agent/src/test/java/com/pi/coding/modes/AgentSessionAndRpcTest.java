package com.pi.coding.modes;

import com.pi.agent.loop.AgentHooks;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.ai.util.PiJson;
import com.pi.coding.core.Extension;
import com.pi.coding.core.SystemPromptBuilder;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSessionAndRpcTest {

    @TempDir
    Path tempDir;

    @Test
    void agentSessionExecutesToolsPersistsJsonlAndEnforcesExtensionHook() throws Exception {
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantToolCalls(List.of(
                        new ContentBlock.ToolCall("tc1", "write", Map.of("path", "hello.txt", "content", "v1")),
                        new ContentBlock.ToolCall("tc2", "bash", Map.of("command", "rm -rf /"))
                )))
                .enqueueResponse(assistantText("File written; dangerous command was blocked."));

        Extension safetyExt = new Extension() {
            @Override
            public AgentHooks.BeforeToolCallResult onBeforeToolCall(AgentHooks.BeforeToolCallContext ctx) {
                if ("bash".equals(ctx.toolCall().name()) && String.valueOf(ctx.args().get("command")).contains("rm -rf")) {
                    return AgentHooks.BeforeToolCallResult.block("Blocked by safety extension");
                }
                return AgentHooks.BeforeToolCallResult.allow();
            }
        };

        SessionManager sm = SessionManager.create(tempDir, tempDir.resolve("sessions"));
        AgentSession session = new AgentSession(tempDir, model, faux, null, sm, List.of(safetyExt), List.of(), null);

        session.prompt("Create hello.txt and run cleanup").join();

        assertEquals("v1", Files.readString(tempDir.resolve("hello.txt")));
        // user + assistant(toolCalls) + toolResult(tc1) + toolResult(tc2) + assistant(final) = 5 entries
        assertEquals(5, sm.allEntries().size());
        assertTrue(Files.exists(sm.sessionFile()));
    }

    @Test
    void rpcServerCorrelatesIdsStreamsJsonlAndHandlesParseErrors() throws Exception {
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantText("RPC hello!"));

        SessionManager sm = SessionManager.inMemory(tempDir);
        AgentSession session = new AgentSession(tempDir, model, faux, null, sm, List.of(), List.of(), null);

        String stdinPayload = String.join("\n",
                "{\"id\":\"req-1\",\"type\":\"get_state\"}",
                "{bad json",
                "{\"id\":\"req-2\",\"type\":\"prompt\",\"message\":\"Hi via RPC\"}"
        ) + "\n";

        ByteArrayInputStream in = new ByteArrayInputStream(stdinPayload.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        new RpcServer(session, tempDir, null, in, out).run();

        String[] lines = out.toString(StandardCharsets.UTF_8).split("\n");
        List<Map<String, Object>> records = new ArrayList<>();
        for (String line : lines) {
            if (!line.isBlank()) {
                records.add(PiJson.parseObject(line));
            }
        }

        // First record: get_state response
        assertEquals("req-1", records.get(0).get("id"));
        assertEquals("response", records.get(0).get("type"));
        assertEquals(true, records.get(0).get("success"));

        // Second record: malformed JSON parse error
        assertEquals("parse", records.get(1).get("command"));
        assertEquals(false, records.get(1).get("success"));

        // Must contain prompt started ack + agent_settled
        boolean hasStartedAck = records.stream().anyMatch(r ->
                "req-2".equals(r.get("id"))
                        && "response".equals(r.get("type"))
                        && Boolean.TRUE.equals(r.get("success"))
                        && r.get("data") instanceof Map<?, ?> d
                        && "started".equals(d.get("disposition")));
        boolean hasSettled = records.stream().anyMatch(r -> "agent_settled".equals(r.get("type")));
        boolean hasTextDelta = records.stream().anyMatch(r ->
                "message_update".equals(r.get("type"))
                        && r.get("message") instanceof Map<?, ?> m
                        && "assistant".equals(m.get("role"))
                        && r.get("assistantMessageEvent") instanceof Map<?, ?> ame
                        && "text_delta".equals(ame.get("type"))
                        && "RPC hello!".equals(ame.get("delta")));

        assertTrue(hasStartedAck);
        assertTrue(hasTextDelta);
        assertTrue(hasSettled);
        assertFalse(records.isEmpty());
    }

    @Test
    void systemPromptIncludesOsShellAndCliReportsLengthAndErrorStatus() {
        String prompt = SystemPromptBuilder.build(tempDir, List.of(), List.of(), null);
        assertTrue(prompt.contains("Operating system:"));
        assertTrue(prompt.contains("shell:"));

        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(buf, true, StandardCharsets.UTF_8);
        InteractiveCliMode.reportTerminalAssistantStatus(Map.of("role", "assistant", "stopReason", "length"), ps);
        InteractiveCliMode.reportTerminalAssistantStatus(Map.of("role", "assistant", "stopReason", "error", "errorMessage", "rate limit"), ps);

        String out = buf.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("[truncated]"));
        assertTrue(out.contains("[error] rate limit"));
    }

    private static Message.AssistantMessage assistantToolCalls(List<ContentBlock.ToolCall> calls) {
        return new Message.AssistantMessage(
                new ArrayList<>(calls), "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.TOOL_USE, null, System.currentTimeMillis(), null
        );
    }

    private static Message.AssistantMessage assistantText(String text) {
        return new Message.AssistantMessage(
                List.of(new ContentBlock.TextContent(text)),
                "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
        );
    }
}
