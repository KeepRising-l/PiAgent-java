package com.pi.ai.provider;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.stream.AssistantMessageEventStream;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class OpenAiCompletionsClientTest {

    @Test
    void accumulatesTextAndFragmentedToolCallsFromSseLines() throws Exception {
        Model model = Model.openAiCompatible("gpt-4o-mini", "openai", "https://api.openai.com/v1");
        AssistantMessageEventStream stream = new AssistantMessageEventStream();

        List<String> sseLines = List.of(
                "data: {\"choices\":[{\"delta\":{\"content\":\"Let me \"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"check.\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"read\",\"arguments\":\"{\\\"path\\\":\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"a.txt\\\"}\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":8,\"total_tokens\":20}}",
                "data: [DONE]"
        );

        OpenAiCompletionsClient.consumeSseStream(sseLines, model, null, stream, System.currentTimeMillis());

        List<AssistantMessageEvent> events = new ArrayList<>();
        for (AssistantMessageEvent e : stream) {
            events.add(e);
        }

        Message.AssistantMessage finalMsg = stream.result().get();
        assertEquals(StopReason.TOOL_USE, finalMsg.stopReason());
        assertEquals("Let me check.", finalMsg.textContent());
        assertEquals(1, finalMsg.toolCalls().size());

        ContentBlock.ToolCall call = finalMsg.toolCalls().get(0);
        assertEquals("call_1", call.id());
        assertEquals("read", call.name());
        assertEquals("a.txt", call.arguments().get("path"));
        assertEquals(20L, finalMsg.usage().totalTokens());
        assertInstanceOf(AssistantMessageEvent.Start.class, events.get(0));
        assertInstanceOf(AssistantMessageEvent.Done.class, events.get(events.size() - 1));
    }
}
