package com.pi.ai.stream;

import com.pi.ai.model.ThinkingLevel;

/**
 * Per-request options passed to StreamFunction.
 */
public record StreamOptions(
        String apiKey,
        ThinkingLevel reasoning,
        CancellationToken signal,
        Integer maxTokens,
        Double temperature
) {
    public static StreamOptions empty() {
        return new StreamOptions(null, null, null, null, null);
    }

    public StreamOptions withApiKey(String apiKey) {
        return new StreamOptions(apiKey, reasoning, signal, maxTokens, temperature);
    }

    public StreamOptions withSignal(CancellationToken signal) {
        return new StreamOptions(apiKey, reasoning, signal, maxTokens, temperature);
    }

    public StreamOptions withReasoning(ThinkingLevel reasoning) {
        return new StreamOptions(apiKey, reasoning, signal, maxTokens, temperature);
    }
}
