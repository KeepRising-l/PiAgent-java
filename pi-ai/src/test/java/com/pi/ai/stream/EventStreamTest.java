package com.pi.ai.stream;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventStreamTest {

    @Test
    void streamsEventsAndResolvesFinalMessageWithDuration() throws Exception {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage pending = new Message.AssistantMessage(
                List.of(), "openai-completions", "openai", "gpt-4o-mini",
                Usage.ZERO, StopReason.PENDING, null, System.currentTimeMillis(), null
        );
        Message.AssistantMessage doneMsg = new Message.AssistantMessage(
                List.of(new ContentBlock.TextContent("hello")),
                "openai-completions", "openai", "gpt-4o-mini",
                new Usage(10, 5, 0, 0, 15), StopReason.STOP, null, System.currentTimeMillis(), null
        );

        stream.push(new AssistantMessageEvent.Start(pending));
        stream.push(new AssistantMessageEvent.TextDelta(0, "hello", pending));
        stream.push(new AssistantMessageEvent.Done(StopReason.STOP, doneMsg));

        List<AssistantMessageEvent> received = new ArrayList<>();
        for (AssistantMessageEvent event : stream) {
            received.add(event);
        }

        assertEquals(3, received.size());
        Message.AssistantMessage result = stream.result().get();
        assertEquals(StopReason.STOP, result.stopReason());
        assertEquals("hello", result.textContent());
        assertNotNull(result.durationMs());
        assertTrue(result.durationMs() >= 0);
    }

    @Test
    void errorEventResolvesResultWithErrorStopReason() throws Exception {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Message.AssistantMessage errMsg = new Message.AssistantMessage(
                List.of(), "openai-completions", "openai", "gpt-4o-mini",
                Usage.ZERO, StopReason.ERROR, "network timeout", System.currentTimeMillis(), null
        );
        stream.push(new AssistantMessageEvent.Error(StopReason.ERROR, errMsg));

        List<AssistantMessageEvent> received = new ArrayList<>();
        for (AssistantMessageEvent event : stream) {
            received.add(event);
        }

        assertEquals(1, received.size());
        assertEquals(StopReason.ERROR, stream.result().get().stopReason());
        assertEquals("network timeout", stream.result().get().errorMessage());
    }
}
