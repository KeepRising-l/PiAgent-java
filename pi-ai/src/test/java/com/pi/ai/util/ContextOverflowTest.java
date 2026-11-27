package com.pi.ai.util;

import com.pi.ai.model.Message;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContextOverflowTest {

    @Test
    void detectsExplicitProviderOverflowPatterns() {
        assertTrue(ContextOverflow.isOverflow(errorMsg("HTTP 400: This model's maximum context length is 128000 tokens"), 128_000));
        assertTrue(ContextOverflow.isOverflow(errorMsg("HTTP 400: context_length_exceeded"), 128_000));
        assertTrue(ContextOverflow.isOverflow(errorMsg("HTTP 400: prompt is too long: 210000 tokens > 200000 maximum"), 200_000));
        assertTrue(ContextOverflow.isOverflow(errorMsg("HTTP 413: Payload Too Large"), 128_000));
        assertTrue(ContextOverflow.isOverflow(errorMsg("Request exceeds the context window"), 128_000));
    }

    @Test
    void excludesRateLimitAndThrottlingErrors() {
        assertFalse(ContextOverflow.isOverflow(errorMsg("HTTP 429: too many tokens per minute, please wait"), 128_000));
        assertFalse(ContextOverflow.isOverflow(errorMsg("Throttling error: too many tokens in rate limit window"), 128_000));
        assertFalse(ContextOverflow.isOverflow(errorMsg("HTTP 401: invalid api key"), 128_000));
    }

    @Test
    void detectsSilentOverflowViaInputUsage() {
        Message.AssistantMessage silent = new Message.AssistantMessage(
                List.of(), "openai-completions", "mock", "mock",
                new Usage(130_000, 10, 0, 0, 130_010),
                StopReason.STOP, null, System.currentTimeMillis(), null
        );
        assertTrue(ContextOverflow.isOverflow(silent, 128_000));
        assertFalse(ContextOverflow.isOverflow(silent, 200_000));
    }

    private static Message.AssistantMessage errorMsg(String err) {
        return new Message.AssistantMessage(
                List.of(), "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.ERROR, err, System.currentTimeMillis(), null
        );
    }
}
