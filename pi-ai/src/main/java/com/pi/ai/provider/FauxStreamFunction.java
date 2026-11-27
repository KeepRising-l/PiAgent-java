package com.pi.ai.provider;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Context;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.stream.AssistantMessageEventStream;
import com.pi.ai.stream.StreamFunction;
import com.pi.ai.stream.StreamOptions;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

/**
 * Deterministic scripted StreamFunction for offline unit tests and teaching,
 * mirroring Pi's faux provider.
 */
public final class FauxStreamFunction implements StreamFunction {

    private final Queue<Function<Context.TranscriptContext, Message.AssistantMessage>> scripted = new ConcurrentLinkedQueue<>();

    public FauxStreamFunction enqueueResponse(Message.AssistantMessage message) {
        scripted.add(ctx -> message);
        return this;
    }

    public FauxStreamFunction enqueueHandler(Function<Context.TranscriptContext, Message.AssistantMessage> handler) {
        scripted.add(handler);
        return this;
    }

    @Override
    public AssistantMessageEventStream stream(Model model, Context.TranscriptContext context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        Function<Context.TranscriptContext, Message.AssistantMessage> next = scripted.poll();
        Message.AssistantMessage response = next != null
                ? next.apply(context)
                : new Message.AssistantMessage(
                        List.of(new ContentBlock.TextContent("No scripted response queued")),
                        model.api(),
                        model.provider(),
                        model.id(),
                        Usage.ZERO,
                        StopReason.STOP,
                        null,
                        System.currentTimeMillis(),
                        null
                );

        if (response.stopReason() == StopReason.ERROR || response.stopReason() == StopReason.ABORTED) {
            stream.push(new AssistantMessageEvent.Error(response.stopReason(), response));
            return stream;
        }

        stream.push(new AssistantMessageEvent.Start(response));
        List<ContentBlock> blocks = response.content();
        for (int i = 0; i < blocks.size(); i++) {
            ContentBlock block = blocks.get(i);
            if (block instanceof ContentBlock.ThinkingContent tc) {
                stream.push(new AssistantMessageEvent.ThinkingStart(i, response));
                stream.push(new AssistantMessageEvent.ThinkingDelta(i, tc.thinking(), response));
                stream.push(new AssistantMessageEvent.ThinkingEnd(i, tc.thinking(), response));
            } else if (block instanceof ContentBlock.TextContent text) {
                stream.push(new AssistantMessageEvent.TextStart(i, response));
                stream.push(new AssistantMessageEvent.TextDelta(i, text.text(), response));
                stream.push(new AssistantMessageEvent.TextEnd(i, text.text(), response));
            } else if (block instanceof ContentBlock.ToolCall call) {
                stream.push(new AssistantMessageEvent.ToolCallStart(i, response));
                stream.push(new AssistantMessageEvent.ToolCallEnd(i, call, response));
            }
        }
        stream.push(new AssistantMessageEvent.Done(response.stopReason(), response));
        return stream;
    }
}
