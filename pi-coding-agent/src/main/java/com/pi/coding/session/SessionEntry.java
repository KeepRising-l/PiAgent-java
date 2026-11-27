package com.pi.coding.session;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.pi.agent.model.AgentMessage;
import com.pi.ai.model.Message;

/**
 * Append-only JSONL tree entries mirroring Pi's session-format.md / session-manager.ts.
 * Each entry after the header references its parentId, forming a branching conversation tree.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = SessionEntry.SessionHeader.class, name = "session"),
        @JsonSubTypes.Type(value = SessionEntry.MessageEntry.class, name = "message"),
        @JsonSubTypes.Type(value = SessionEntry.ModelChangeEntry.class, name = "model_change"),
        @JsonSubTypes.Type(value = SessionEntry.ThinkingLevelChangeEntry.class, name = "thinking_level_change"),
        @JsonSubTypes.Type(value = SessionEntry.CompactionEntry.class, name = "compaction"),
        @JsonSubTypes.Type(value = SessionEntry.BranchSummaryEntry.class, name = "branch_summary")
})
public sealed interface SessionEntry permits
        SessionEntry.SessionHeader,
        SessionEntry.MessageEntry,
        SessionEntry.ModelChangeEntry,
        SessionEntry.ThinkingLevelChangeEntry,
        SessionEntry.CompactionEntry,
        SessionEntry.BranchSummaryEntry {

    int CURRENT_VERSION = 3;

    String id();

    String timestamp();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SessionHeader(
            int version,
            String id,
            String timestamp,
            String cwd,
            String parentSession
    ) implements SessionEntry {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record MessageEntry(
            String id,
            String parentId,
            String timestamp,
            Message message
    ) implements SessionEntry {
        public AgentMessage toAgentMessage() {
            return AgentMessage.of(message);
        }
    }

    record ModelChangeEntry(
            String id,
            String parentId,
            String timestamp,
            String provider,
            String modelId
    ) implements SessionEntry {
    }

    record ThinkingLevelChangeEntry(
            String id,
            String parentId,
            String timestamp,
            String thinkingLevel
    ) implements SessionEntry {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CompactionEntry(
            String id,
            String parentId,
            String timestamp,
            String summary,
            String firstKeptEntryId,
            long tokensBefore
    ) implements SessionEntry {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BranchSummaryEntry(
            String id,
            String parentId,
            String timestamp,
            String fromId,
            String summary
    ) implements SessionEntry {
    }
}
