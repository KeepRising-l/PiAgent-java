package com.pi.ai.provider;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Exponential backoff + jitter retry policy for transient HTTP/network failures in pi-ai.
 */
public record RetryPolicy(
        int maxRetries,
        long initialDelayMs,
        long maxDelayMs,
        double jitterFactor
) {
    public RetryPolicy {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        if (initialDelayMs < 0) {
            throw new IllegalArgumentException("initialDelayMs must be >= 0");
        }
        if (maxDelayMs < 0) {
            throw new IllegalArgumentException("maxDelayMs must be >= 0");
        }
        jitterFactor = Math.max(0.0, Math.min(1.0, jitterFactor));
    }

    public static RetryPolicy defaultPolicy() {
        return new RetryPolicy(3, 1000L, 15_000L, 0.2);
    }

    public static RetryPolicy noRetry() {
        return new RetryPolicy(0, 0L, 0L, 0.0);
    }

    public record RetryEvent(
            int attempt,
            int maxAttempts,
            long delayMs,
            int statusCode,
            String errorMessage
    ) {
    }

    public static boolean isRetryableStatus(int statusCode) {
        return statusCode == 408
                || statusCode == 429
                || statusCode == 500
                || statusCode == 502
                || statusCode == 503
                || statusCode == 504
                || statusCode == 529;
    }

    /**
     * Computes backoff delay in milliseconds. Honors Retry-After header when present and valid.
     *
     * @param attempt          1-based retry attempt index
     * @param retryAfterHeader optional Retry-After HTTP header value (seconds or RFC-1123 date)
     * @param randomUnit       random value in [0.0, 1.0) used for +/- jitter
     */
    public long computeDelayMs(int attempt, String retryAfterHeader, double randomUnit) {
        Long headerMs = parseRetryAfterMs(retryAfterHeader);
        if (headerMs != null) {
            return Math.max(0L, Math.min(maxDelayMs, headerMs));
        }
        if (initialDelayMs == 0L || maxDelayMs == 0L) {
            return 0L;
        }
        int shift = Math.min(20, Math.max(0, attempt - 1));
        long base;
        try {
            base = Math.multiplyExact(initialDelayMs, 1L << shift);
        } catch (ArithmeticException overflow) {
            base = maxDelayMs;
        }
        long capped = Math.min(maxDelayMs, base);
        if (jitterFactor == 0.0) {
            return capped;
        }
        double clampedRand = Math.max(0.0, Math.min(1.0, randomUnit));
        double factor = 1.0 + (clampedRand * 2.0 - 1.0) * jitterFactor;
        return Math.max(0L, Math.min(maxDelayMs, Math.round(capped * factor)));
    }

    static Long parseRetryAfterMs(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String trimmed = header.trim();
        try {
            long seconds = Long.parseLong(trimmed);
            return seconds < 0 ? 0L : seconds * 1000L;
        } catch (NumberFormatException ignored) {
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            long diffMs = Duration.between(ZonedDateTime.now(target.getZone()), target).toMillis();
            return Math.max(0L, diffMs);
        } catch (Exception ignored) {
            return null;
        }
    }
}
