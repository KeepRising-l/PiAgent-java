package com.pi.agent.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Snapshot of transcript messages and executable tools passed into the agent loop.
 */
public final class AgentContext {

    private final List<AgentMessage> messages;
    private final List<AgentTool> tools;

    public AgentContext(List<AgentMessage> messages, List<AgentTool> tools) {
        this.messages = new ArrayList<>(messages == null ? List.of() : messages);
        this.tools = new ArrayList<>(tools == null ? List.of() : tools);
    }

    public List<AgentMessage> messages() {
        return messages;
    }

    public List<AgentTool> tools() {
        return tools;
    }
}
