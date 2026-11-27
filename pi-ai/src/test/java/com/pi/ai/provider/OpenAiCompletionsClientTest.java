package com.pi.ai.provider;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Context;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.stream.AssistantMessageEventStream;
import com.pi.ai.stream.CancellationToken;
import com.pi.ai.stream.StreamOptions;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void retriesOn429WithRetryAfterAndSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int n = calls.incrementAndGet();
            if (n <= 2) {
                exchange.getResponseHeaders().add("Retry-After", "0");
                byte[] body = "{\"error\":\"rate limit\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            } else {
                String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"recovered\"}}]}\n"
                        + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n"
                        + "data: [DONE]\n";
                byte[] body = sse.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            Model model = Model.openAiCompatible("test-model", "test", baseUrl);
            List<RetryPolicy.RetryEvent> retries = new CopyOnWriteArrayList<>();
            OpenAiCompletionsClient client = new OpenAiCompletionsClient(
                    HttpClient.newHttpClient(),
                    new RetryPolicy(3, 10L, 100L, 0.0)
            ).onRetry(retries::add);

            Context.TranscriptContext ctx = new Context("sys", List.of(Message.UserMessage.text("hi")), List.of()).normalize();
            Message.AssistantMessage result = client.stream(model, ctx, StreamOptions.empty()).result().get(5, TimeUnit.SECONDS);

            assertEquals(StopReason.STOP, result.stopReason());
            assertEquals("recovered", result.textContent());
            assertEquals(3, calls.get());
            assertEquals(2, retries.size());
            assertEquals(429, retries.get(0).statusCode());
            assertEquals(0L, retries.get(0).delayMs());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsRetryingAfterMaxRetriesOn503() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            byte[] body = "upstream unavailable".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            Model model = Model.openAiCompatible("test-model", "test", baseUrl);
            OpenAiCompletionsClient client = new OpenAiCompletionsClient(
                    HttpClient.newHttpClient(),
                    new RetryPolicy(2, 5L, 20L, 0.0)
            );
            Context.TranscriptContext ctx = new Context("sys", List.of(Message.UserMessage.text("hi")), List.of()).normalize();
            Message.AssistantMessage result = client.stream(model, ctx, StreamOptions.empty()).result().get(5, TimeUnit.SECONDS);

            assertEquals(StopReason.ERROR, result.stopReason());
            assertTrue(result.errorMessage().contains("HTTP 503"));
            assertEquals(3, calls.get()); // 1 initial + 2 retries
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotRetryOn401Or413() throws Exception {
        for (int status : List.of(401, 413)) {
            AtomicInteger calls = new AtomicInteger();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                calls.incrementAndGet();
                byte[] body = ("err " + status).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            });
            server.start();
            try {
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
                Model model = Model.openAiCompatible("test-model", "test", baseUrl);
                OpenAiCompletionsClient client = new OpenAiCompletionsClient(
                        HttpClient.newHttpClient(),
                        new RetryPolicy(3, 10L, 100L, 0.0)
                );
                Context.TranscriptContext ctx = new Context("sys", List.of(Message.UserMessage.text("hi")), List.of()).normalize();
                Message.AssistantMessage result = client.stream(model, ctx, StreamOptions.empty()).result().get(5, TimeUnit.SECONDS);

                assertEquals(StopReason.ERROR, result.stopReason());
                assertEquals(1, calls.get(), "Status " + status + " must not be retried");
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void cancelsImmediatelyDuringRetryBackoff() throws Exception {
        CountDownLatch retryEntered = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = "rate limited".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            Model model = Model.openAiCompatible("test-model", "test", baseUrl);
            OpenAiCompletionsClient client = new OpenAiCompletionsClient(
                    HttpClient.newHttpClient(),
                    new RetryPolicy(3, 10_000L, 10_000L, 0.0)
            ).onRetry(ev -> retryEntered.countDown());

            CancellationToken signal = new CancellationToken();
            Context.TranscriptContext ctx = new Context("sys", List.of(Message.UserMessage.text("hi")), List.of()).normalize();
            long start = System.currentTimeMillis();
            AssistantMessageEventStream stream = client.stream(model, ctx, StreamOptions.empty().withSignal(signal));

            assertTrue(retryEntered.await(3, TimeUnit.SECONDS));
            signal.cancel();

            Message.AssistantMessage result = stream.result().get(3, TimeUnit.SECONDS);
            long elapsed = System.currentTimeMillis() - start;
            assertEquals(StopReason.ABORTED, result.stopReason());
            assertTrue(elapsed < 3000L, "Expected fast wake-up on cancel, took " + elapsed + "ms");
        } finally {
            server.stop(0);
        }
    }
}
