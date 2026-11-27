package com.pi.ai.stream;

import com.pi.ai.model.Message;

/**
 * Event stream for a single assistant response, automatically recording durationMs
 * from stream creation until the final Done or Error event.
 */
public final class AssistantMessageEventStream extends EventStream<AssistantMessageEvent, Message.AssistantMessage> {

    private final long startedAtNanos = System.nanoTime();

    public AssistantMessageEventStream() {
        super(
                event -> event instanceof AssistantMessageEvent.Done || event instanceof AssistantMessageEvent.Error,
                event -> {
                    if (event instanceof AssistantMessageEvent.Done done) {
                        return done.message();
                    }
                    if (event instanceof AssistantMessageEvent.Error err) {
                        return err.error();
                    }
                    throw new IllegalStateException("Unexpected terminal event: " + event);
                }
        );
    }

    @Override
    public synchronized void push(AssistantMessageEvent event) {
        if (event instanceof AssistantMessageEvent.Done done) {
            super.push(new AssistantMessageEvent.Done(done.reason(), stampDuration(done.message())));
            return;
        }
        if (event instanceof AssistantMessageEvent.Error err) {
            super.push(new AssistantMessageEvent.Error(err.reason(), stampDuration(err.error())));
            return;
        }
        super.push(event);
    }

    private Message.AssistantMessage stampDuration(Message.AssistantMessage message) {
        if (message.durationMs() != null) {
            return message;
        }
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
        return message.withDurationMs(elapsedMs);
    }
}
