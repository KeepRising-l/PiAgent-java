package com.pi.ai.model;

/**
 * Descriptor of an LLM model endpoint and capabilities.
 */
public record Model(
        String id,
        String name,
        String api,
        String provider,
        String baseUrl,
        boolean reasoning,
        int contextWindow,
        int maxTokens
) {
    public static Model openAiCompatible(String id, String provider, String baseUrl) {
        return openAiCompatible(id, provider, baseUrl, 0);
    }

    public static Model openAiCompatible(String id, String provider, String baseUrl, int maxTokens) {
        return new Model(id, id, "openai-completions", provider, baseUrl, false, 128_000, maxTokens);
    }
}
