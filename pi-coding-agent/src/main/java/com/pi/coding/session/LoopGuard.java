package com.pi.coding.session;

import com.pi.agent.loop.AgentHooks;
import com.pi.ai.model.StopReason;
import com.pi.ai.util.PiJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Harness-level loop guard wired into AgentSession via AgentHooks (without modifying AgentLoop):
 * 1. Enforces maxTurns limit per prompt run via FinishTurn.
 * 2. Detects consecutive identical (toolName + canonical args) calls via BeforeToolCall:
 *    - First blocks with a corrective prompt so the model can change approach.
 *    - Hard-terminates the loop if the model ignores the warning and keeps repeating.
 */
public final class LoopGuard {

    private int turnCount = 0;
    private String lastFingerprint = null;
    private int consecutiveIdentical = 0;

    public synchronized void reset() {
        this.turnCount = 0;
        this.lastFingerprint = null;
        this.consecutiveIdentical = 0;
    }

    public synchronized AgentHooks.BeforeToolCallResult checkToolCall(
            String toolName,
            Map<String, Object> args,
            RecoveryConfig config,
            Consumer<AgentSessionEvent> emit
    ) {
        int limit = config == null ? 0 : config.maxConsecutiveIdenticalToolCalls();
        if (limit <= 0) {
            return AgentHooks.BeforeToolCallResult.allow();
        }
        String fp = fingerprint(toolName, args);
        if (fp.equals(lastFingerprint)) {
            consecutiveIdentical++;
        } else {
            lastFingerprint = fp;
            consecutiveIdentical = 1;
        }

        if (consecutiveIdentical >= limit + 2) {
            String reason = "Loop guard: tool '" + toolName + "' was called " + consecutiveIdentical
                    + " times consecutively with identical arguments; terminating execution.";
            if (emit != null) {
                emit.accept(new AgentSessionEvent.LoopGuardTriggered("identical_tool_loop", reason, true));
            }
            return new AgentHooks.BeforeToolCallResult(true, reason, true);
        }

        if (consecutiveIdentical >= limit) {
            String reason = "Loop guard: tool '" + toolName + "' was called " + consecutiveIdentical
                    + " times in a row with identical arguments. Stop repeating the same call; "
                    + "try a different approach or ask the user for clarification.";
            if (emit != null) {
                emit.accept(new AgentSessionEvent.LoopGuardTriggered("identical_tool_loop", reason, false));
            }
            return AgentHooks.BeforeToolCallResult.block(reason);
        }

        return AgentHooks.BeforeToolCallResult.allow();
    }

    public synchronized AgentHooks.TurnDecision checkFinishTurn(
            AgentHooks.TurnContext ctx,
            RecoveryConfig config,
            Consumer<AgentSessionEvent> emit
    ) {
        if (ctx == null || ctx.message() == null) {
            return AgentHooks.TurnDecision.NORMAL;
        }
        StopReason stop = ctx.message().stopReason();
        if (stop == StopReason.ERROR || stop == StopReason.ABORTED) {
            return AgentHooks.TurnDecision.NORMAL;
        }
        turnCount++;
        int maxTurns = config == null ? 0 : config.maxTurns();
        if (maxTurns > 0 && turnCount >= maxTurns && !ctx.message().toolCalls().isEmpty()) {
            String reason = "Loop guard: reached max turns (" + maxTurns + "); stopping execution.";
            if (emit != null) {
                emit.accept(new AgentSessionEvent.LoopGuardTriggered("max_turns", reason, true));
            }
            return AgentHooks.TurnDecision.END;
        }
        return AgentHooks.TurnDecision.NORMAL;
    }

    static String fingerprint(String toolName, Map<String, Object> args) {
        Object canonical = canonicalize(args == null ? Map.of() : args);
        return toolName + ":" + PiJson.stringify(canonical);
    }

    private static Object canonicalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), canonicalize(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> normalized = new ArrayList<>(list.size());
            for (Object item : list) {
                normalized.add(canonicalize(item));
            }
            return normalized;
        }
        return value;
    }
}
