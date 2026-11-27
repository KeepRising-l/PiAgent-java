package com.pi.ai.stream;

import com.pi.ai.model.Context;
import com.pi.ai.model.Model;

/**
 * Unified streaming contract for LLM providers.
 * Implementations must not throw for request/runtime failures after returning the stream;
 * failures must be emitted via AssistantMessageEvent.Error with StopReason.ERROR or ABORTED.
 */
@FunctionalInterface
public interface StreamFunction {
    AssistantMessageEventStream stream(Model model, Context.TranscriptContext context, StreamOptions options);
}
