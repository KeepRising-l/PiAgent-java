package com.pi.ai.stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.StopReason;

/**
 * Streaming protocol events emitted during a single LLM response,
 * mirroring Pi's AssistantMessageEvent tagged union.
 */
public sealed interface AssistantMessageEvent permits
        AssistantMessageEvent.Start,
        AssistantMessageEvent.TextStart,
        AssistantMessageEvent.TextDelta,
        AssistantMessageEvent.TextEnd,
        AssistantMessageEvent.ThinkingStart,
        AssistantMessageEvent.ThinkingDelta,
        AssistantMessageEvent.ThinkingEnd,
        AssistantMessageEvent.ToolCallStart,
        AssistantMessageEvent.ToolCallDelta,
        AssistantMessageEvent.ToolCallEnd,
        AssistantMessageEvent.Done,
        AssistantMessageEvent.Error {

    @JsonProperty("type")
    default String type() {
        if (this instanceof Start) return "start";
        if (this instanceof TextStart) return "text_start";
        if (this instanceof TextDelta) return "text_delta";
        if (this instanceof TextEnd) return "text_end";
        if (this instanceof ThinkingStart) return "thinking_start";
        if (this instanceof ThinkingDelta) return "thinking_delta";
        if (this instanceof ThinkingEnd) return "thinking_end";
        if (this instanceof ToolCallStart) return "toolcall_start";
        if (this instanceof ToolCallDelta) return "toolcall_delta";
        if (this instanceof ToolCallEnd) return "toolcall_end";
        if (this instanceof Done) return "done";
        if (this instanceof Error) return "error";
        return "unknown";
    }

    record Start(Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record TextStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record TextDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record TextEnd(int contentIndex, String content, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ThinkingStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ThinkingDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ThinkingEnd(int contentIndex, String content, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ToolCallStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ToolCallDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record ToolCallEnd(int contentIndex, ContentBlock.ToolCall toolCall, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    record Done(StopReason reason, Message.AssistantMessage message) implements AssistantMessageEvent {
    }

    record Error(StopReason reason, Message.AssistantMessage error) implements AssistantMessageEvent {
    }
}
