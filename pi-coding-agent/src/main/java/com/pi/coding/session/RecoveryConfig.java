package com.pi.coding.session;

/**
 * Harness auto-recovery & loop-guard settings for AgentSession.
 */
public record RecoveryConfig(
        boolean autoCompactionEnabled,
        double compactionThresholdRatio,
        int keepRecentMessages,
        int maxTurns,
        int maxConsecutiveIdenticalToolCalls
) {
    public RecoveryConfig {
        if (compactionThresholdRatio <= 0.0 || compactionThresholdRatio > 1.0) {
            throw new IllegalArgumentException("compactionThresholdRatio must be in (0.0, 1.0]");
        }
        if (keepRecentMessages < 1) {
            throw new IllegalArgumentException("keepRecentMessages must be >= 1");
        }
    }

    public static RecoveryConfig defaults() {
        return new RecoveryConfig(true, 0.80, 4, 25, 3);
    }

    public RecoveryConfig withAutoCompactionEnabled(boolean enabled) {
        return new RecoveryConfig(enabled, compactionThresholdRatio, keepRecentMessages, maxTurns, maxConsecutiveIdenticalToolCalls);
    }

    public RecoveryConfig withCompactionThresholdRatio(double ratio) {
        return new RecoveryConfig(autoCompactionEnabled, ratio, keepRecentMessages, maxTurns, maxConsecutiveIdenticalToolCalls);
    }

    public RecoveryConfig withKeepRecentMessages(int keep) {
        return new RecoveryConfig(autoCompactionEnabled, compactionThresholdRatio, keep, maxTurns, maxConsecutiveIdenticalToolCalls);
    }

    public RecoveryConfig withMaxTurns(int turns) {
        return new RecoveryConfig(autoCompactionEnabled, compactionThresholdRatio, keepRecentMessages, turns, maxConsecutiveIdenticalToolCalls);
    }

    public RecoveryConfig withMaxConsecutiveIdenticalToolCalls(int count) {
        return new RecoveryConfig(autoCompactionEnabled, compactionThresholdRatio, keepRecentMessages, maxTurns, count);
    }
}
