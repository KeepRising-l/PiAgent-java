package com.pi.coding.core;

import com.pi.agent.loop.AgentHooks;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;

import java.util.List;

/**
 * Extension SPI allowing plugins/guardrails/custom tools to hook into AgentSession
 * without modifying core code (Java counterpart of Pi's Extension factory API).
 */
public interface Extension {

    default String name() {
        return getClass().getSimpleName();
    }

    default List<AgentTool> additionalTools() {
        return List.of();
    }

    default AgentHooks.BeforeToolCallResult onBeforeToolCall(AgentHooks.BeforeToolCallContext ctx) {
        return AgentHooks.BeforeToolCallResult.allow();
    }

    default AgentToolResult onAfterToolCall(AgentHooks.AfterToolCallContext ctx) {
        return ctx.result();
    }

    default String appendSystemPrompt() {
        return null;
    }
}
