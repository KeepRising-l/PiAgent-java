package com.pi.ai.model;

import java.util.Map;

/**
 * Tool declaration sent to an LLM provider (name, description, and JSON Schema parameters).
 */
public record ToolDefinition(
        String name,
        String description,
        Map<String, Object> parameters
) {
}
