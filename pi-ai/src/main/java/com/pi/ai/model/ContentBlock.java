package com.pi.ai.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Content block inside a message, using Jackson polymorphic type field "type"
 * matching Pi's tagged union (text, thinking, image, toolCall).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ContentBlock.TextContent.class, name = "text"),
        @JsonSubTypes.Type(value = ContentBlock.ThinkingContent.class, name = "thinking"),
        @JsonSubTypes.Type(value = ContentBlock.ImageContent.class, name = "image"),
        @JsonSubTypes.Type(value = ContentBlock.ToolCall.class, name = "toolCall")
})
public sealed interface ContentBlock permits
        ContentBlock.TextContent,
        ContentBlock.ThinkingContent,
        ContentBlock.ImageContent,
        ContentBlock.ToolCall {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TextContent(String text) implements ContentBlock {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ThinkingContent(String thinking, String thinkingSignature) implements ContentBlock {
        public ThinkingContent(String thinking) {
            this(thinking, null);
        }
    }

    record ImageContent(String data, String mimeType) implements ContentBlock {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ToolCall(
            String id,
            String name,
            Map<String, Object> arguments,
            String argumentsError
    ) implements ContentBlock {
        public ToolCall(String id, String name, Map<String, Object> arguments) {
            this(id, name, arguments == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(arguments)), null);
        }
    }
}
