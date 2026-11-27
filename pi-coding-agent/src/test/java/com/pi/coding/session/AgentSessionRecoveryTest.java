package com.pi.coding.session;

import com.pi.agent.model.AgentMessage;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSessionRecoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void compactionSafeCutNeverOrphansToolResultMessage() {
        SessionManager sm = SessionManager.inMemory(tempDir);
        sm.appendMessage(Message.UserMessage.text("u1"));
        String a1Id = sm.appendMessage(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc1", "read", Map.of("path", "a.txt")))));
        sm.appendMessage(toolResult("tc1", "read", "content A"));
        sm.appendMessage(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc2", "read", Map.of("path", "b.txt")))));
        sm.appendMessage(toolResult("tc2", "read", "content B"));
        sm.appendMessage(assistantText("done"));

        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction().enqueueResponse(assistantText("summary of u1"));

        // 6 messages with keep=4 => naive cut is index 2 (tr1), which would orphan tr1.
        // Safe cut must move backward to index 1 (a1Id) so a1 + tr1 stay paired.
        Compaction.CompactionResult res = Compaction.compact(sm, model, faux, null, 4);
        assertTrue(res.compacted());
        assertEquals(a1Id, res.firstKeptEntryId());

        List<AgentMessage> rebuilt = sm.buildSessionContext().messages();
        // index 0 is [Compaction Summary] UserMessage, index 1 must be a1 (AssistantMessage), NOT ToolResultMessage
        assertInstanceOf(Message.UserMessage.class, ((AgentMessage.LlmMessage) rebuilt.get(0)).message());
        assertInstanceOf(Message.AssistantMessage.class, ((AgentMessage.LlmMessage) rebuilt.get(1)).message());
    }

    @Test
    void autoRecoversFromContextOverflowAndEmitsSingleAgentSettled() {
        SessionManager sm = SessionManager.inMemory(tempDir);
        for (int i = 1; i <= 4; i++) {
            sm.appendMessage(Message.UserMessage.text("earlier question " + i));
            sm.appendMessage(assistantText("earlier answer " + i));
        }

        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                // 1st attempt fails with context overflow
                .enqueueResponse(assistantError("HTTP 400: This model's maximum context length is 128000 tokens"))
                // Compaction summary call
                .enqueueResponse(assistantText("Concise summary of earlier turns"))
                // Automatic continueRun() retry succeeds
                .enqueueResponse(assistantText("Recovered answer after compaction!"));

        AgentSession session = new AgentSession(
                tempDir, model, faux, null, sm, List.of(), List.of(), null, RecoveryConfig.defaults()
        );

        List<AgentSessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);

        List<AgentMessage> result = session.prompt("new prompt").join();

        long settledCount = events.stream().filter(e -> e instanceof AgentSessionEvent.AgentSettled).count();
        assertEquals(1L, settledCount, "AgentSettled must fire exactly once after recovery");

        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.CompactionStart cs && "overflow".equals(cs.reason())));
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.CompactionEnd ce
                && "overflow".equals(ce.reason()) && ce.compacted() && ce.willRetry()));

        // Verify recovered assistant response was returned and persisted on active branch without the error message
        boolean hasRecovered = result.stream().anyMatch(m -> m instanceof AgentMessage.LlmMessage llm
                && llm.message() instanceof Message.AssistantMessage am
                && "Recovered answer after compaction!".equals(am.textContent()));
        assertTrue(hasRecovered);

        boolean activeBranchHasError = sm.getBranch().stream().anyMatch(e -> e instanceof SessionEntry.MessageEntry me
                && me.message() instanceof Message.AssistantMessage am
                && am.stopReason() == StopReason.ERROR);
        assertFalse(activeBranchHasError, "Failed overflow message must be rolled back from active branch");
    }

    @Test
    void overflowRecoveryAttemptsAtMostOnce() {
        SessionManager sm = SessionManager.inMemory(tempDir);
        for (int i = 1; i <= 4; i++) {
            sm.appendMessage(Message.UserMessage.text("q" + i));
            sm.appendMessage(assistantText("a" + i));
        }

        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantError("HTTP 400: context_length_exceeded"))
                .enqueueResponse(assistantText("Summary"))
                // Retry ALSO overflows -> must NOT loop infinitely
                .enqueueResponse(assistantError("HTTP 400: context_length_exceeded"));

        AgentSession session = new AgentSession(
                tempDir, model, faux, null, sm, List.of(), List.of(), null, RecoveryConfig.defaults()
        );

        List<AgentSessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);

        session.prompt("huge prompt").join();

        long compactionCount = events.stream().filter(e -> e instanceof AgentSessionEvent.CompactionStart).count();
        long settledCount = events.stream().filter(e -> e instanceof AgentSessionEvent.AgentSettled).count();
        assertEquals(1L, compactionCount);
        assertEquals(1L, settledCount);
    }

    @Test
    void proactiveThresholdAutoCompactionTriggersBeforeOverflow() {
        SessionManager sm = SessionManager.inMemory(tempDir);
        String padding = "x".repeat(200); // ~50 tokens per message
        for (int i = 1; i <= 4; i++) {
            sm.appendMessage(Message.UserMessage.text("q" + i + " " + padding));
            sm.appendMessage(assistantText("a" + i + " " + padding));
        }

        // Tiny contextWindow = 200 tokens -> 80% threshold = 160 tokens, well below ~400 existing tokens
        Model tinyModel = new Model("tiny", "tiny", "openai-completions", "mock", "http://localhost", false, 200, 0);
        FauxStreamFunction faux = new FauxStreamFunction()
                // Threshold compaction summary
                .enqueueResponse(assistantText("Short summary"))
                // Main prompt response
                .enqueueResponse(assistantText("Fresh reply"));

        AgentSession session = new AgentSession(
                tempDir, tinyModel, faux, null, sm, List.of(), List.of(), null,
                RecoveryConfig.defaults().withKeepRecentMessages(2)
        );

        List<AgentSessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);

        session.prompt("next").join();

        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.CompactionStart cs && "threshold".equals(cs.reason())));
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.CompactionEnd ce
                && "threshold".equals(ce.reason()) && ce.compacted() && !ce.willRetry()));
    }

    @Test
    void loopGuardStopsExecutionAtMaxTurns() throws Exception {
        Files.writeString(tempDir.resolve("a.txt"), "hello");
        AtomicInteger modelCalls = new AtomicInteger();
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc1", "read", Map.of("path", "a.txt", "offset", 1)))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc2", "read", Map.of("path", "a.txt", "offset", 2)))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc3", "read", Map.of("path", "a.txt", "offset", 3)))));

        AgentSession session = new AgentSession(
                tempDir, model, (m, ctx, opts) -> {
                    modelCalls.incrementAndGet();
                    return faux.stream(m, ctx, opts);
                }, null, SessionManager.inMemory(tempDir), List.of(), List.of(), null,
                RecoveryConfig.defaults().withMaxTurns(2)
        );

        List<AgentSessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);

        session.prompt("keep reading forever").join();

        assertEquals(2, modelCalls.get(), "Loop must stop after maxTurns=2");
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.LoopGuardTriggered lg
                && "max_turns".equals(lg.guardType()) && lg.terminated()));
    }

    @Test
    void loopGuardDetectsIdenticalToolCallsRegardlessOfKeyOrderAndHardTerminates() throws Exception {
        Files.writeString(tempDir.resolve("a.txt"), "hello");
        Map<String, Object> argsOrderA = new LinkedHashMap<>();
        argsOrderA.put("path", "a.txt");
        argsOrderA.put("offset", 1);

        Map<String, Object> argsOrderB = new LinkedHashMap<>();
        argsOrderB.put("offset", 1);
        argsOrderB.put("path", "a.txt");

        AtomicInteger modelCalls = new AtomicInteger();
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc1", "read", argsOrderA))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc2", "read", argsOrderB))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc3", "read", argsOrderA))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc4", "read", argsOrderB))))
                .enqueueResponse(assistantToolCalls(List.of(new ContentBlock.ToolCall("tc5", "read", argsOrderA))))
                .enqueueResponse(assistantText("Should not reach turn 6 after hard terminate"));

        AgentSession session = new AgentSession(
                tempDir, model, (m, ctx, opts) -> {
                    modelCalls.incrementAndGet();
                    return faux.stream(m, ctx, opts);
                }, null, SessionManager.inMemory(tempDir), List.of(), List.of(), null,
                RecoveryConfig.defaults().withMaxConsecutiveIdenticalToolCalls(3).withMaxTurns(20)
        );

        List<AgentSessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);

        session.prompt("repeat identical read").join();

        // Turns 1..2 allowed, turn 3 & 4 blocked (nudge), turn 5 (limit+2) hard-terminates loop
        assertEquals(5, modelCalls.get());
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.LoopGuardTriggered lg
                && "identical_tool_loop".equals(lg.guardType()) && !lg.terminated()));
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentSessionEvent.LoopGuardTriggered lg
                && "identical_tool_loop".equals(lg.guardType()) && lg.terminated()));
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

    private static Message.AssistantMessage assistantError(String error) {
        return new Message.AssistantMessage(
                List.of(), "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.ERROR, error, System.currentTimeMillis(), null
        );
    }

    private static Message.ToolResultMessage toolResult(String callId, String toolName, String text) {
        return new Message.ToolResultMessage(
                callId, toolName, List.of(new ContentBlock.TextContent(text)),
                null, false, System.currentTimeMillis(), 1L
        );
    }
}
