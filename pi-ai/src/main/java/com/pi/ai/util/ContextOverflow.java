package com.pi.ai.util;

import com.pi.ai.model.Message;
import com.pi.ai.model.StopReason;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Provider-agnostic detector for context window overflow errors, mirroring Pi's overflow.ts.
 * Distinguishes true context overflows from rate-limit/throttling errors (e.g. TPM limits).
 */
public final class ContextOverflow {

    private static final List<Pattern> EXCLUSION_PATTERNS = List.of(
            Pattern.compile("HTTP\\s+429\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("rate[_\\s-]?limit", Pattern.CASE_INSENSITIVE),
            Pattern.compile("too many requests", Pattern.CASE_INSENSITIVE),
            Pattern.compile("throttl", Pattern.CASE_INSENSITIVE),
            Pattern.compile("tokens per minute|\\btpm\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("requests per minute|\\brpm\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("insufficient_quota|quota exceeded", Pattern.CASE_INSENSITIVE),
            Pattern.compile("service unavailable", Pattern.CASE_INSENSITIVE)
    );

    private static final List<Pattern> OVERFLOW_PATTERNS = List.of(
            Pattern.compile("HTTP\\s+413\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("context_length_exceeded", Pattern.CASE_INSENSITIVE),
            Pattern.compile("maximum context length", Pattern.CASE_INSENSITIVE),
            Pattern.compile("prompt (?:is )?too long", Pattern.CASE_INSENSITIVE),
            Pattern.compile("prompt exceeds max length", Pattern.CASE_INSENSITIVE),
            Pattern.compile("exceeds? (?:the )?(?:model'?s? )?(?:max(?:imum)? )?context (?:window|length|limit)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("context (?:window|length) exceeded", Pattern.CASE_INSENSITIVE),
            Pattern.compile("too many tokens", Pattern.CASE_INSENSITIVE),
            Pattern.compile("input (?:is )?too long", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?:request|payload) (?:body )?too large", Pattern.CASE_INSENSITIVE),
            Pattern.compile("token limit exceeded|exceeded.*token limit", Pattern.CASE_INSENSITIVE)
    );

    private ContextOverflow() {
    }

    /**
     * Checks whether the assistant message indicates a context overflow:
     * 1. Explicit provider error matching known overflow patterns (excluding rate-limit/TPM errors)
     * 2. Silent overflow where reported input token usage exceeds the model's contextWindow
     */
    public static boolean isOverflow(Message.AssistantMessage message, int contextWindow) {
        if (message == null) {
            return false;
        }
        if (message.stopReason() == StopReason.ERROR) {
            String err = message.errorMessage();
            if (err == null || err.isBlank()) {
                return false;
            }
            for (Pattern excl : EXCLUSION_PATTERNS) {
                if (excl.matcher(err).find()) {
                    return false;
                }
            }
            for (Pattern p : OVERFLOW_PATTERNS) {
                if (p.matcher(err).find()) {
                    return true;
                }
            }
            return false;
        }
        return contextWindow > 0
                && message.usage() != null
                && message.usage().input() > contextWindow;
    }
}
