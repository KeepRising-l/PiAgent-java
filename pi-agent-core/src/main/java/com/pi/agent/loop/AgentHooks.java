package com.pi.agent.loop;

import com.pi.agent.model.AgentContext;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.ThinkingLevel;

import java.util.List;
import java.util.Map;

/**
 * Interceptor and lifecycle hook contracts mirroring Pi's AgentLoopConfig callbacks.
 */
public final class AgentHooks {

    private AgentHooks() {
    }

    public record BeforeToolCallContext(
            Message.AssistantMessage assistantMessage,
            ContentBlock.ToolCall toolCall,
            Map<String, Object> args,
            AgentContext context
    ) {
    }

    public record BeforeToolCallResult(boolean block, String reason, boolean terminate) {
        public static BeforeToolCallResult allow() {
            return new BeforeToolCallResult(false, null, false);
        }

        public static BeforeToolCallResult block(String reason) {
            return new BeforeToolCallResult(true, reason, false);
        }
    }

    @FunctionalInterface
    public interface BeforeToolCall {
        BeforeToolCallResult onBeforeToolCall(BeforeToolCallContext ctx);
    }

    public record AfterToolCallContext(
            Message.AssistantMessage assistantMessage,
            ContentBlock.ToolCall toolCall,
            Map<String, Object> args,
            AgentToolResult result,
            AgentContext context
    ) {
    }

    @FunctionalInterface
    public interface AfterToolCall {
        AgentToolResult onAfterToolCall(AfterToolCallContext ctx);
    }

    public record TurnContext(
            Message.AssistantMessage message,
            List<Message.ToolResultMessage> toolResults,
            AgentContext context,
            List<AgentMessage> newMessages
    ) {
    }

    public enum TurnDecision {
        NORMAL,
        CONTINUE,
        END
    }

    @FunctionalInterface
    public interface FinishTurn {
        TurnDecision onFinishTurn(TurnContext ctx);
    }

    public record LoopTurnUpdate(
            AgentContext context,
            List<AgentMessage> messages,
            Model model,
            ThinkingLevel thinkingLevel
    ) {
    }

    @FunctionalInterface
    public interface PrepareNextTurn {
        LoopTurnUpdate onPrepareNextTurn(TurnContext ctx);
    }
}
