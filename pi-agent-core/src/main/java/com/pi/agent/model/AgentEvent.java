package com.pi.agent.model;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.pi.ai.model.Message;
import com.pi.ai.stream.AssistantMessageEvent;

import java.util.List;
import java.util.Map;

/**
 * Lifecycle events emitted by AgentLoop and Agent for UI/RPC/Session subscribers.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = AgentEvent.AgentStart.class, name = "agent_start"),
        @JsonSubTypes.Type(value = AgentEvent.AgentEnd.class, name = "agent_end"),
        @JsonSubTypes.Type(value = AgentEvent.TurnStart.class, name = "turn_start"),
        @JsonSubTypes.Type(value = AgentEvent.TurnEnd.class, name = "turn_end"),
        @JsonSubTypes.Type(value = AgentEvent.MessageStart.class, name = "message_start"),
        @JsonSubTypes.Type(value = AgentEvent.MessageUpdate.class, name = "message_update"),
        @JsonSubTypes.Type(value = AgentEvent.MessageEnd.class, name = "message_end"),
        @JsonSubTypes.Type(value = AgentEvent.ToolExecutionStart.class, name = "tool_execution_start"),
        @JsonSubTypes.Type(value = AgentEvent.ToolExecutionUpdate.class, name = "tool_execution_update"),
        @JsonSubTypes.Type(value = AgentEvent.ToolExecutionEnd.class, name = "tool_execution_end")
})
public sealed interface AgentEvent permits
        AgentEvent.AgentStart,
        AgentEvent.AgentEnd,
        AgentEvent.TurnStart,
        AgentEvent.TurnEnd,
        AgentEvent.MessageStart,
        AgentEvent.MessageUpdate,
        AgentEvent.MessageEnd,
        AgentEvent.ToolExecutionStart,
        AgentEvent.ToolExecutionUpdate,
        AgentEvent.ToolExecutionEnd {

    record AgentStart() implements AgentEvent {
    }

    record AgentEnd(List<AgentMessage> messages) implements AgentEvent {
    }

    record TurnStart() implements AgentEvent {
    }

    record TurnEnd(AgentMessage message, List<Message.ToolResultMessage> toolResults) implements AgentEvent {
    }

    record MessageStart(AgentMessage message) implements AgentEvent {
    }

    record MessageUpdate(AgentMessage message, AssistantMessageEvent assistantMessageEvent) implements AgentEvent {
    }

    record MessageEnd(AgentMessage message) implements AgentEvent {
    }

    record ToolExecutionStart(String toolCallId, String toolName, Map<String, Object> args) implements AgentEvent {
    }

    record ToolExecutionUpdate(
            String toolCallId,
            String toolName,
            Map<String, Object> args,
            AgentToolResult partialResult
    ) implements AgentEvent {
    }

    record ToolExecutionEnd(
            String toolCallId,
            String toolName,
            AgentToolResult result,
            boolean isError,
            Long durationMs
    ) implements AgentEvent {
    }
}
