package com.pi.agent.model;

import com.pi.ai.model.ToolDefinition;
import com.pi.ai.stream.CancellationToken;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Executable tool contract exposed to pi-agent-core.
 * Concrete tools live in higher layers (e.g. pi-coding-agent) via Dependency Inversion.
 */
public interface AgentTool {

    String name();

    String description();

    Map<String, Object> parametersSchema();

    default ToolExecutionMode executionMode() {
        return ToolExecutionMode.PARALLEL;
    }

    default ToolDefinition toDefinition() {
        return new ToolDefinition(name(), description(), parametersSchema());
    }

    AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception;
}
