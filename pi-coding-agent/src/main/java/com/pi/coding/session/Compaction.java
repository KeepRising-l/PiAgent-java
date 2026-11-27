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
        SessionEntry.CompactionEntry latestCompaction = null;
        int compactionIndex = -1;
        for (int i = 0; i < branch.size(); i++) {
            if (branch.get(i) instanceof SessionEntry.CompactionEntry ce) {
                latestCompaction = ce;
                compactionIndex = i;
            }
        }

        List<SessionEntry.MessageEntry> msgEntries = new ArrayList<>();
        if (latestCompaction != null) {
            boolean keeping = false;
            for (int i = 0; i < branch.size(); i++) {
                SessionEntry e = branch.get(i);
                if (e.id().equals(latestCompaction.firstKeptEntryId())) {
                    keeping = true;
                }
                if (keeping && i < compactionIndex
                        && e instanceof SessionEntry.MessageEntry me
                        && !(me.message() instanceof Message.SystemMessage)) {
                    msgEntries.add(me);
                }
            }
            for (int i = compactionIndex + 1; i < branch.size(); i++) {
                if (branch.get(i) instanceof SessionEntry.MessageEntry me
                        && !(me.message() instanceof Message.SystemMessage)) {
                    msgEntries.add(me);
                }
            }
        } else {
            for (SessionEntry entry : branch) {
                if (entry instanceof SessionEntry.MessageEntry me
                        && !(me.message() instanceof Message.SystemMessage)) {
                    msgEntries.add(me);
                }
            }
        }

        int cutIdx = findSafeCutIndex(msgEntries, keepRecentMessages);
        if (cutIdx <= 0 || cutIdx >= msgEntries.size()) {
            return new CompactionResult(false, null, null, 0L);
        }

        List<SessionEntry.MessageEntry> older = msgEntries.subList(0, cutIdx);
        SessionEntry.MessageEntry firstKept = msgEntries.get(cutIdx);

        long estimatedTokensBefore = estimateTokens(msgEntries);
        if (latestCompaction != null && latestCompaction.summary() != null) {
            estimatedTokensBefore += Math.max(1L, latestCompaction.summary().length() / 4L);
        }
        StringBuilder transcriptBuilder = new StringBuilder();
        if (latestCompaction != null && latestCompaction.summary() != null && !latestCompaction.summary().isBlank()) {
            transcriptBuilder.append("PREVIOUS SUMMARY:\n").append(latestCompaction.summary()).append("\n\n");
        }
        transcriptBuilder.append(formatTranscript(older));
        String transcriptText = transcriptBuilder.toString();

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

    /**
     * Finds a safe compaction cut index that never splits an AssistantMessage(tool_calls)
     * from its immediately following ToolResultMessage entries.
     */
    static int findSafeCutIndex(List<SessionEntry.MessageEntry> msgEntries, int keepRecentMessages) {
        int keep = Math.max(1, keepRecentMessages);
        if (msgEntries.size() <= Math.max(2, keep)) {
            return -1;
        }
        int initialCut = msgEntries.size() - keep;
        int cut = initialCut;
        while (cut > 0 && msgEntries.get(cut).message() instanceof Message.ToolResultMessage) {
            cut--;
        }
        if (cut > 0) {
            return cut;
        }
        // Walking backward reached index 0; try moving forward past the tool result block instead.
        int fwd = initialCut;
        while (fwd < msgEntries.size() && msgEntries.get(fwd).message() instanceof Message.ToolResultMessage) {
            fwd++;
        }
        return (fwd > 0 && fwd < msgEntries.size()) ? fwd : -1;
    }

    public static long estimateTokens(List<SessionEntry.MessageEntry> entries) {
        long chars = 0;
        for (SessionEntry.MessageEntry me : entries) {
            chars += messageCharCount(me.message());
        }
        return Math.max(1L, chars / 4L);
    }

    public static long estimateAgentMessageTokens(List<com.pi.agent.model.AgentMessage> messages) {
        long chars = 0;
        for (com.pi.agent.model.AgentMessage am : messages) {
            if (am instanceof com.pi.agent.model.AgentMessage.LlmMessage llm) {
                chars += messageCharCount(llm.message());
            }
        }
        return chars == 0L ? 0L : Math.max(1L, chars / 4L);
    }

    private static long messageCharCount(Message m) {
        if (m instanceof Message.SystemMessage s) return s.content() == null ? 0L : s.content().length();
        if (m instanceof Message.UserMessage u) return u.textContent().length();
        if (m instanceof Message.AssistantMessage a) return a.textContent().length() + a.toolCalls().size() * 80L;
        if (m instanceof Message.ToolResultMessage t) return t.textContent().length();
        return 0L;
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
