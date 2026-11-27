package com.pi.ai.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.List;

/**
 * Canonical LLM transcript message types (system, user, assistant, toolResult),
 * mirroring Pi's Message tagged union.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "role")
@JsonSubTypes({
        @JsonSubTypes.Type(value = Message.SystemMessage.class, name = "system"),
        @JsonSubTypes.Type(value = Message.UserMessage.class, name = "user"),
        @JsonSubTypes.Type(value = Message.AssistantMessage.class, name = "assistant"),
        @JsonSubTypes.Type(value = Message.ToolResultMessage.class, name = "toolResult")
})
public sealed interface Message permits
        Message.SystemMessage,
        Message.UserMessage,
        Message.AssistantMessage,
        Message.ToolResultMessage {

    long timestamp();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SystemMessage(
            String content,
            List<ToolDefinition> toolsAdded,
            List<String> toolsRemoved,
            long timestamp
    ) implements Message {
        public static SystemMessage of(String content, List<ToolDefinition> tools) {
            return new SystemMessage(content, tools == null ? List.of() : List.copyOf(tools), List.of(), System.currentTimeMillis());
        }
    }

    record UserMessage(
            List<ContentBlock> content,
            long timestamp
    ) implements Message {
        public static UserMessage text(String text) {
            return new UserMessage(List.of(new ContentBlock.TextContent(text)), System.currentTimeMillis());
        }

        public String textContent() {
            StringBuilder sb = new StringBuilder();
            for (ContentBlock block : content) {
                if (block instanceof ContentBlock.TextContent tc) {
                    sb.append(tc.text());
                }
            }
            return sb.toString();
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AssistantMessage(
            List<ContentBlock> content,
            String api,
            String provider,
            String model,
            Usage usage,
            StopReason stopReason,
            String errorMessage,
            long timestamp,
            Long durationMs
    ) implements Message {

        public List<ContentBlock.ToolCall> toolCalls() {
            return content.stream()
                    .filter(b -> b instanceof ContentBlock.ToolCall)
                    .map(b -> (ContentBlock.ToolCall) b)
                    .toList();
        }

        public String textContent() {
            StringBuilder sb = new StringBuilder();
            for (ContentBlock block : content) {
                if (block instanceof ContentBlock.TextContent tc) {
                    sb.append(tc.text());
                }
            }
            return sb.toString();
        }

        public AssistantMessage withDurationMs(long durationMs) {
            return new AssistantMessage(content, api, provider, model, usage, stopReason, errorMessage, timestamp, durationMs);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ToolResultMessage(
            String toolCallId,
            String toolName,
            List<ContentBlock> content,
            Object details,
            boolean isError,
            long timestamp,
            Long durationMs
    ) implements Message {
        public String textContent() {
            StringBuilder sb = new StringBuilder();
            for (ContentBlock block : content) {
                if (block instanceof ContentBlock.TextContent tc) {
                    sb.append(tc.text());
                }
            }
            return sb.toString();
        }
    }
}
