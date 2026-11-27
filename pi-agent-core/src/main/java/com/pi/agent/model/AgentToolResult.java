package com.pi.agent.model;

import com.pi.ai.model.ContentBlock;

import java.util.List;

/**
 * Result produced by an AgentTool execution (or partial update).
 */
public record AgentToolResult(
        List<ContentBlock> content,
        Object details,
        boolean isError,
        boolean terminate
) {
    public static AgentToolResult text(String text) {
        return new AgentToolResult(List.of(new ContentBlock.TextContent(text)), null, false, false);
    }

    public static AgentToolResult text(String text, Object details) {
        return new AgentToolResult(List.of(new ContentBlock.TextContent(text)), details, false, false);
    }

    public static AgentToolResult error(String errorText) {
        return new AgentToolResult(List.of(new ContentBlock.TextContent(errorText)), null, true, false);
    }
}
