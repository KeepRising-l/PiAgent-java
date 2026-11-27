package com.pi.coding.session;

import com.pi.ai.model.Context;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.stream.AssistantMessageEventStream;
import com.pi.ai.stream.StreamFunction;
import com.pi.ai.stream.StreamOptions;

import java.util.ArrayList;
import java.util.List;

/**
 * Non-destructive context compaction: summarizes older branch messages via the LLM
 * and appends a CompactionEntry to SessionManager while leaving raw entries untouched.
 */
public final class Compaction {

    private static final String COMPACT_SYSTEM_PROMPT = """
            You are performing context compaction for a coding agent session.
            Summarize the conversation so far concisely, preserving:
            1. User goals and constraints
            2. Decisions made and files read/modified
            3. Errors encountered, test results, and exact next steps
            Output only the structured summary.""";

    private Compaction() {
    }

    public record CompactionResult(
            boolean compacted,
            String summary,
            String firstKeptEntryId,
            long tokensBefore
    ) {
    }

    public static CompactionResult compact(
            SessionManager sessionManager,
            Model model,
            StreamFunction streamFn,
            String apiKey,
            int keepRecentMessages
    ) {
        List<SessionEntry> branch = sessionManager.getBranch();
        List<SessionEntry.MessageEntry> msgEntries = new ArrayList<>();
        for (SessionEntry entry : branch) {
            if (entry instanceof SessionEntry.MessageEntry me
                    && !(me.message() instanceof Message.SystemMessage)) {
                msgEntries.add(me);
            }
        }

        if (msgEntries.size() <= Math.max(2, keepRecentMessages)) {
            return new CompactionResult(false, null, null, 0L);
        }

        int cutIdx = msgEntries.size() - keepRecentMessages;
        List<SessionEntry.MessageEntry> older = msgEntries.subList(0, cutIdx);
        SessionEntry.MessageEntry firstKept = msgEntries.get(cutIdx);

        long estimatedTokensBefore = estimateTokens(msgEntries);
        String transcriptText = formatTranscript(older);

        Context.TranscriptContext compactCtx = new Context(
                COMPACT_SYSTEM_PROMPT,
                List.of(Message.UserMessage.text("Summarize these earlier turns:\n\n" + transcriptText)),
                List.of()
        ).normalize();

        String summary;
        try {
            AssistantMessageEventStream stream = streamFn.stream(
                    model,
                    compactCtx,
                    StreamOptions.empty().withApiKey(apiKey)
            );
            Message.AssistantMessage resp = stream.result().join();
            if (resp.stopReason() == StopReason.ERROR || resp.textContent().isBlank()) {
                summary = fallbackSummary(older);
            } else {
                summary = resp.textContent();
            }
        } catch (Exception e) {
            summary = fallbackSummary(older);
        }

        sessionManager.appendCompaction(summary, firstKept.id(), estimatedTokensBefore);
        return new CompactionResult(true, summary, firstKept.id(), estimatedTokensBefore);
    }

    public static long estimateTokens(List<SessionEntry.MessageEntry> entries) {
        long chars = 0;
        for (SessionEntry.MessageEntry me : entries) {
            Message m = me.message();
            if (m instanceof Message.UserMessage u) chars += u.textContent().length();
            else if (m instanceof Message.AssistantMessage a) chars += a.textContent().length() + a.toolCalls().size() * 80L;
            else if (m instanceof Message.ToolResultMessage t) chars += t.textContent().length();
        }
        return Math.max(1L, chars / 4L);
    }

    private static String formatTranscript(List<SessionEntry.MessageEntry> entries) {
        StringBuilder sb = new StringBuilder();
        for (SessionEntry.MessageEntry me : entries) {
            Message m = me.message();
            if (m instanceof Message.UserMessage u) {
                sb.append("USER: ").append(u.textContent()).append("\n");
            } else if (m instanceof Message.AssistantMessage a) {
                sb.append("ASSISTANT: ").append(a.textContent());
                if (!a.toolCalls().isEmpty()) {
                    sb.append(" [tools: ");
                    sb.append(String.join(", ", a.toolCalls().stream().map(tc -> tc.name()).toList()));
                    sb.append("]");
                }
                sb.append("\n");
            } else if (m instanceof Message.ToolResultMessage t) {
                String txt = t.textContent();
                if (txt.length() > 300) {
                    txt = txt.substring(0, 300) + "...";
                }
                sb.append("TOOL(").append(t.toolName()).append("): ").append(txt).append("\n");
            }
        }
        return sb.toString();
    }

    private static String fallbackSummary(List<SessionEntry.MessageEntry> older) {
        return "Compacted " + older.size() + " earlier messages. Latest topic: "
                + formatTranscript(older.subList(Math.max(0, older.size() - 2), older.size()));
    }
}
