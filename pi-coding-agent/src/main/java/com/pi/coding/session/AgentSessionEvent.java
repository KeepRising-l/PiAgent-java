package com.pi.coding.session;

import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.model.Message;
import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.util.PiJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strongly-typed session events emitted by AgentSession, with deterministic JSONL wire serialization.
 */
public sealed interface AgentSessionEvent permits
        AgentSessionEvent.AgentStart,
        AgentSessionEvent.AgentEnd,
        AgentSessionEvent.TurnStart,
        AgentSessionEvent.TurnEnd,
        AgentSessionEvent.MessageStart,
        AgentSessionEvent.MessageUpdate,
        AgentSessionEvent.MessageEnd,
        AgentSessionEvent.ToolExecutionStart,
        AgentSessionEvent.ToolExecutionUpdate,
        AgentSessionEvent.ToolExecutionEnd,
        AgentSessionEvent.AgentSettled,
        AgentSessionEvent.CompactionStart,
        AgentSessionEvent.CompactionEnd,
        AgentSessionEvent.AutoRetryStart,
        AgentSessionEvent.LoopGuardTriggered {

    String type();

    Map<String, Object> toWireMap();

    record AgentStart() implements AgentSessionEvent {
        @Override
        public String type() {
            return "agent_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            return Map.of("type", type());
        }
    }

    record AgentEnd(List<Object> messages) implements AgentSessionEvent {
        @Override
        public String type() {
            return "agent_end";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("messages", messages);
            return m;
        }
    }

    record TurnStart() implements AgentSessionEvent {
        @Override
        public String type() {
            return "turn_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            return Map.of("type", type());
        }
    }

    record TurnEnd(Object message, List<Message.ToolResultMessage> toolResults) implements AgentSessionEvent {
        @Override
        public String type() {
            return "turn_end";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("message", message);
            m.put("toolResults", toolResults);
            return m;
        }
    }

    record MessageStart(Object message) implements AgentSessionEvent {
        @Override
        public String type() {
            return "message_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("message", message);
            return m;
        }
    }

    record MessageUpdate(Object message, AssistantMessageEvent assistantMessageEvent) implements AgentSessionEvent {
        @Override
        public String type() {
            return "message_update";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("message", message);
            m.put("assistantMessageEvent", serializeAssistantEvent(assistantMessageEvent));
            return m;
        }
    }

    record MessageEnd(Object message) implements AgentSessionEvent {
        @Override
        public String type() {
            return "message_end";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("message", message);
            return m;
        }
    }

    record ToolExecutionStart(String toolCallId, String toolName, Map<String, Object> args) implements AgentSessionEvent {
        @Override
        public String type() {
            return "tool_execution_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("toolCallId", toolCallId);
            m.put("toolName", toolName);
            m.put("args", args);
            return m;
        }
    }

    record ToolExecutionUpdate(String toolCallId, String toolName, Map<String, Object> args, AgentToolResult partialResult)
            implements AgentSessionEvent {
        @Override
        public String type() {
            return "tool_execution_update";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("toolCallId", toolCallId);
            m.put("toolName", toolName);
            m.put("args", args);
            m.put("partialResult", partialResult);
            return m;
        }
    }

    record ToolExecutionEnd(String toolCallId, String toolName, AgentToolResult result, boolean isError, Long durationMs)
            implements AgentSessionEvent {
        @Override
        public String type() {
            return "tool_execution_end";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("toolCallId", toolCallId);
            m.put("toolName", toolName);
            m.put("result", result);
            m.put("isError", isError);
            m.put("durationMs", durationMs);
            return m;
        }
    }

    record AgentSettled() implements AgentSessionEvent {
        @Override
        public String type() {
            return "agent_settled";
        }

        @Override
        public Map<String, Object> toWireMap() {
            return Map.of("type", type());
        }
    }

    record CompactionStart(String reason) implements AgentSessionEvent {
        public CompactionStart() {
            this("manual");
        }

        @Override
        public String type() {
            return "compaction_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("reason", reason == null ? "manual" : reason);
            return m;
        }
    }

    record CompactionEnd(String reason, boolean compacted, long tokensBefore, String summary, boolean willRetry)
            implements AgentSessionEvent {
        public CompactionEnd(boolean compacted, long tokensBefore, String summary) {
            this("manual", compacted, tokensBefore, summary, false);
        }

        @Override
        public String type() {
            return "compaction_end";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("reason", reason == null ? "manual" : reason);
            m.put("compacted", compacted);
            m.put("tokensBefore", tokensBefore);
            m.put("willRetry", willRetry);
            if (summary != null) {
                m.put("summary", summary);
            }
            return m;
        }
    }

    record AutoRetryStart(int attempt, int maxAttempts, long delayMs, int statusCode, String errorMessage)
            implements AgentSessionEvent {
        @Override
        public String type() {
            return "auto_retry_start";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("attempt", attempt);
            m.put("maxAttempts", maxAttempts);
            m.put("delayMs", delayMs);
            m.put("statusCode", statusCode);
            if (errorMessage != null) {
                m.put("errorMessage", errorMessage);
            }
            return m;
        }
    }

    record LoopGuardTriggered(String guardType, String reason, boolean terminated)
            implements AgentSessionEvent {
        @Override
        public String type() {
            return "loop_guard_triggered";
        }

        @Override
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type());
            m.put("guardType", guardType);
            m.put("reason", reason);
            m.put("terminated", terminated);
            return m;
        }
    }

    static AgentSessionEvent fromAgentEvent(AgentEvent event) {
        if (event instanceof AgentEvent.AgentStart) {
            return new AgentStart();
        } else if (event instanceof AgentEvent.AgentEnd ae) {
            return new AgentEnd(unwrapMessages(ae.messages()));
        } else if (event instanceof AgentEvent.TurnStart) {
            return new TurnStart();
        } else if (event instanceof AgentEvent.TurnEnd te) {
            return new TurnEnd(unwrapMessage(te.message()), te.toolResults());
        } else if (event instanceof AgentEvent.MessageStart ms) {
            return new MessageStart(unwrapMessage(ms.message()));
        } else if (event instanceof AgentEvent.MessageUpdate mu) {
            return new MessageUpdate(unwrapMessage(mu.message()), mu.assistantMessageEvent());
        } else if (event instanceof AgentEvent.MessageEnd me) {
            return new MessageEnd(unwrapMessage(me.message()));
        } else if (event instanceof AgentEvent.ToolExecutionStart ts) {
            return new ToolExecutionStart(ts.toolCallId(), ts.toolName(), ts.args());
        } else if (event instanceof AgentEvent.ToolExecutionUpdate tu) {
            return new ToolExecutionUpdate(tu.toolCallId(), tu.toolName(), tu.args(), tu.partialResult());
        } else if (event instanceof AgentEvent.ToolExecutionEnd te) {
            return new ToolExecutionEnd(te.toolCallId(), te.toolName(), te.result(), te.isError(), te.durationMs());
        }
        throw new IllegalArgumentException("Unknown AgentEvent: " + event);
    }

    static List<Object> unwrapMessages(List<AgentMessage> messages) {
        return messages.stream().map(AgentSessionEvent::unwrapMessage).toList();
    }

    @SuppressWarnings("unchecked")
    private static Object unwrapMessage(AgentMessage msg) {
        if (msg instanceof AgentMessage.LlmMessage llm) {
            Message inner = llm.message();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("role", roleOf(inner));
            out.putAll(PiJson.mapper().convertValue(inner, Map.class));
            return out;
        }
        if (msg instanceof AgentMessage.CustomMessage custom) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "custom");
            m.put("customType", custom.customType());
            m.put("payload", custom.payload());
            m.put("timestamp", custom.timestamp());
            return m;
        }
        return msg;
    }

    private static String roleOf(Message msg) {
        if (msg instanceof Message.SystemMessage) return "system";
        if (msg instanceof Message.UserMessage) return "user";
        if (msg instanceof Message.AssistantMessage) return "assistant";
        if (msg instanceof Message.ToolResultMessage) return "toolResult";
        return "unknown";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> serializeAssistantEvent(AssistantMessageEvent event) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", event.type());
        Map<String, Object> fields = PiJson.mapper().convertValue(event, Map.class);
        out.putAll(fields);
        return out;
    }
}
