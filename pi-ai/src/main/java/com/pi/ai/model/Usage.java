package com.pi.ai.model;

/**
 * Token accounting reported for a single model response.
 */
public record Usage(
        long input,
        long output,
        long cacheRead,
        long cacheWrite,
        long totalTokens
) {
    public static final Usage ZERO = new Usage(0, 0, 0, 0, 0);
}
