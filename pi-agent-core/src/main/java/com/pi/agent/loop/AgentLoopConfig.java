package com.pi.agent.loop;

import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.ToolExecutionMode;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.ThinkingLevel;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Configuration passed to AgentLoop for a single run.
 */
public record AgentLoopConfig(
        Model model,
        ThinkingLevel reasoning,
        Function<String, String> apiKeyResolver,
        Function<List<AgentMessage>, List<Message>> convertToLlm,
        Function<List<AgentMessage>, List<AgentMessage>> transformContext,
        ToolExecutionMode toolExecutionMode,
        Supplier<List<AgentMessage>> getSteeringMessages,
        Supplier<List<AgentMessage>> getFollowUpMessages,
        AgentHooks.BeforeToolCall beforeToolCall,
        AgentHooks.AfterToolCall afterToolCall,
        AgentHooks.PrepareNextTurn prepareNextTurn,
        AgentHooks.FinishTurn finishTurn
) {
    public static Builder builder(Model model) {
        return new Builder(model);
    }

    public static final class Builder {
        private final Model model;
        private ThinkingLevel reasoning = ThinkingLevel.OFF;
        private Function<String, String> apiKeyResolver;
        private Function<List<AgentMessage>, List<Message>> convertToLlm = AgentLoopConfig::defaultConvertToLlm;
        private Function<List<AgentMessage>, List<AgentMessage>> transformContext;
        private ToolExecutionMode toolExecutionMode = ToolExecutionMode.PARALLEL;
        private Supplier<List<AgentMessage>> getSteeringMessages = List::of;
        private Supplier<List<AgentMessage>> getFollowUpMessages = List::of;
        private AgentHooks.BeforeToolCall beforeToolCall;
        private AgentHooks.AfterToolCall afterToolCall;
        private AgentHooks.PrepareNextTurn prepareNextTurn;
        private AgentHooks.FinishTurn finishTurn;

        private Builder(Model model) {
            this.model = model;
        }

        public Builder reasoning(ThinkingLevel reasoning) {
            this.reasoning = reasoning == null ? ThinkingLevel.OFF : reasoning;
            return this;
        }

        public Builder apiKeyResolver(Function<String, String> apiKeyResolver) {
            this.apiKeyResolver = apiKeyResolver;
            return this;
        }

        public Builder convertToLlm(Function<List<AgentMessage>, List<Message>> convertToLlm) {
            this.convertToLlm = convertToLlm;
            return this;
        }

        public Builder transformContext(Function<List<AgentMessage>, List<AgentMessage>> transformContext) {
            this.transformContext = transformContext;
            return this;
        }

        public Builder toolExecutionMode(ToolExecutionMode toolExecutionMode) {
            this.toolExecutionMode = toolExecutionMode == null ? ToolExecutionMode.PARALLEL : toolExecutionMode;
            return this;
        }

        public Builder getSteeringMessages(Supplier<List<AgentMessage>> getSteeringMessages) {
            this.getSteeringMessages = getSteeringMessages == null ? List::of : getSteeringMessages;
            return this;
        }

        public Builder getFollowUpMessages(Supplier<List<AgentMessage>> getFollowUpMessages) {
            this.getFollowUpMessages = getFollowUpMessages == null ? List::of : getFollowUpMessages;
            return this;
        }

        public Builder beforeToolCall(AgentHooks.BeforeToolCall beforeToolCall) {
            this.beforeToolCall = beforeToolCall;
            return this;
        }

        public Builder afterToolCall(AgentHooks.AfterToolCall afterToolCall) {
            this.afterToolCall = afterToolCall;
            return this;
        }

        public Builder prepareNextTurn(AgentHooks.PrepareNextTurn prepareNextTurn) {
            this.prepareNextTurn = prepareNextTurn;
            return this;
        }

        public Builder finishTurn(AgentHooks.FinishTurn finishTurn) {
            this.finishTurn = finishTurn;
            return this;
        }

        public AgentLoopConfig build() {
            return new AgentLoopConfig(
                    model,
                    reasoning,
                    apiKeyResolver,
                    convertToLlm,
                    transformContext,
                    toolExecutionMode,
                    getSteeringMessages,
                    getFollowUpMessages,
                    beforeToolCall,
                    afterToolCall,
                    prepareNextTurn,
                    finishTurn
            );
        }
    }

    public static List<Message> defaultConvertToLlm(List<AgentMessage> messages) {
        return messages.stream()
                .filter(m -> m instanceof AgentMessage.LlmMessage)
                .map(m -> ((AgentMessage.LlmMessage) m).message())
                .toList();
    }
}
