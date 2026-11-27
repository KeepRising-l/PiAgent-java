package com.pi.agent.model;

import com.pi.ai.model.Message;

/**
 * Extensible message type used inside the agent loop.
 * Wraps either a standard LLM Message or an app/UI custom message that
 * convertToLlm filters or transforms before sending to the provider.
 */
public sealed interface AgentMessage permits AgentMessage.LlmMessage, AgentMessage.CustomMessage {

    long timestamp();

    static AgentMessage of(Message message) {
        return new LlmMessage(message);
    }

    static AgentMessage custom(String customType, Object payload) {
        return new CustomMessage(customType, payload, System.currentTimeMillis());
    }

    record LlmMessage(Message message) implements AgentMessage {
        @Override
        public long timestamp() {
            return message.timestamp();
        }
    }

    record CustomMessage(String customType, Object payload, long timestamp) implements AgentMessage {
    }
}
