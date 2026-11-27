package com.pi.ai.provider;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Context;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.ThinkingLevel;
import com.pi.ai.model.ToolDefinition;
import com.pi.ai.model.Usage;
import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.stream.AssistantMessageEventStream;
import com.pi.ai.stream.CancellationToken;
import com.pi.ai.stream.StreamFunction;
import com.pi.ai.stream.StreamOptions;
import com.pi.ai.util.PiJson;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * OpenAI Chat Completions streaming provider implementing Pi's StreamFunction contract.
 * Encodes all HTTP/network/parse errors and cancellations as AssistantMessageEvent.Error
 * without throwing out of the stream.
 */
public final class OpenAiCompletionsClient implements StreamFunction {

    private static final ExecutorService STREAM_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pi-ai-openai-stream");
        t.setDaemon(true);
        return t;
    });

    private final HttpClient httpClient;
    private final RetryPolicy retryPolicy;
    private volatile Consumer<RetryPolicy.RetryEvent> retryListener;

    public OpenAiCompletionsClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build(), RetryPolicy.defaultPolicy());
    }

    public OpenAiCompletionsClient(HttpClient httpClient) {
        this(httpClient, RetryPolicy.defaultPolicy());
    }

    public OpenAiCompletionsClient(HttpClient httpClient, RetryPolicy retryPolicy) {
        this.httpClient = httpClient;
        this.retryPolicy = retryPolicy == null ? RetryPolicy.defaultPolicy() : retryPolicy;
    }

    public RetryPolicy retryPolicy() {
        return retryPolicy;
    }

    public OpenAiCompletionsClient onRetry(Consumer<RetryPolicy.RetryEvent> listener) {
        this.retryListener = listener;
        return this;
    }

    @Override
    public AssistantMessageEventStream stream(Model model, Context.TranscriptContext context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        StreamOptions opts = options == null ? StreamOptions.empty() : options;

        STREAM_EXECUTOR.submit(() -> executeStream(model, context, opts, stream));
        return stream;
    }

    private void executeStream(
            Model model,
            Context.TranscriptContext context,
            StreamOptions options,
            AssistantMessageEventStream stream
    ) {
        long startedAt = System.currentTimeMillis();
        CancellationToken signal = options.signal();
        if (signal != null && signal.isCancelled()) {
            emitTerminalError(stream, model, StopReason.ABORTED, "Request aborted", startedAt);
            return;
        }

        HttpRequest request;
        try {
            Map<String, Object> body = buildRequestBody(model, context, options);
            String endpoint = resolveEndpoint(model.baseUrl());
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(PiJson.stringify(body)));

            String apiKey = options.apiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + apiKey);
            }
            request = reqBuilder.build();
        } catch (Exception e) {
            emitTerminalError(stream, model, StopReason.ERROR, e.getMessage(), startedAt);
            return;
        }

        for (int attempt = 0; ; attempt++) {
            if (signal != null && signal.isCancelled()) {
                emitTerminalError(stream, model, StopReason.ABORTED, "Request aborted", startedAt);
                return;
            }

            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                StopReason reason = (signal != null && signal.isCancelled()) ? StopReason.ABORTED : StopReason.ERROR;
                String msg = reason == StopReason.ABORTED ? "Request aborted" : "Request interrupted";
                emitTerminalError(stream, model, reason, msg, startedAt);
                return;
            } catch (Exception e) {
                if (signal != null && signal.isCancelled()) {
                    emitTerminalError(stream, model, StopReason.ABORTED, "Request aborted", startedAt);
                    return;
                }
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                if (e instanceof IOException && attempt < retryPolicy.maxRetries()) {
                    int nextAttempt = attempt + 1;
                    long delayMs = retryPolicy.computeDelayMs(nextAttempt, null, ThreadLocalRandom.current().nextDouble());
                    notifyRetry(new RetryPolicy.RetryEvent(nextAttempt, retryPolicy.maxRetries(), delayMs, 0, msg));
                    if (!sleepCancellable(delayMs, signal)) {
                        emitTerminalError(stream, model, StopReason.ABORTED, "Request aborted", startedAt);
                        return;
                    }
                    continue;
                }
                emitTerminalError(stream, model, StopReason.ERROR, msg, startedAt);
                return;
            }

            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                String errorBody;
                try (InputStream errStream = response.body()) {
                    errorBody = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    errorBody = e.getMessage() != null ? e.getMessage() : "";
                }
                String errText = "HTTP " + status + ": " + truncate(errorBody, 400);
                if (RetryPolicy.isRetryableStatus(status)
                        && attempt < retryPolicy.maxRetries()
                        && (signal == null || !signal.isCancelled())) {
                    String retryAfter = response.headers().firstValue("Retry-After").orElse(null);
                    int nextAttempt = attempt + 1;
                    long delayMs = retryPolicy.computeDelayMs(nextAttempt, retryAfter, ThreadLocalRandom.current().nextDouble());
                    notifyRetry(new RetryPolicy.RetryEvent(nextAttempt, retryPolicy.maxRetries(), delayMs, status, errText));
                    if (!sleepCancellable(delayMs, signal)) {
                        emitTerminalError(stream, model, StopReason.ABORTED, "Request aborted", startedAt);
                        return;
                    }
                    continue;
                }
                emitTerminalError(stream, model, StopReason.ERROR, errText, startedAt);
                return;
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                consumeSseStream(reader.lines()::iterator, model, signal, stream, startedAt);
            } catch (Exception e) {
                StopReason reason = (signal != null && signal.isCancelled()) ? StopReason.ABORTED : StopReason.ERROR;
                String msg = reason == StopReason.ABORTED ? "Request aborted" : e.getMessage();
                emitTerminalError(stream, model, reason, msg, startedAt);
            }
            return;
        }
    }

    private void notifyRetry(RetryPolicy.RetryEvent event) {
        Consumer<RetryPolicy.RetryEvent> listener = this.retryListener;
        if (listener != null) {
            try {
                listener.accept(event);
            } catch (Exception ignored) {
            }
        }
    }

    static boolean sleepCancellable(long delayMs, CancellationToken signal) {
        if (signal != null && signal.isCancelled()) {
            return false;
        }
        if (delayMs <= 0L) {
            return true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        Runnable unreg = signal != null ? signal.onCancel(latch::countDown) : null;
        try {
            latch.await(delayMs, TimeUnit.MILLISECONDS);
            return signal == null || !signal.isCancelled();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (unreg != null) {
                unreg.run();
            }
        }
    }

    /**
     * Parses OpenAI SSE lines and emits AssistantMessageEvent sequence into stream.
     * Package-private/public so unit tests can verify streaming accumulation offline.
     */
    public static void consumeSseStream(
            Iterable<String> lines,
            Model model,
            CancellationToken signal,
            AssistantMessageEventStream stream,
            long startedAt
    ) {
        Accumulator acc = new Accumulator(model, startedAt);
        stream.push(new AssistantMessageEvent.Start(acc.snapshot(StopReason.PENDING)));

        for (String rawLine : lines) {
            if (signal != null && signal.isCancelled()) {
                acc.finishOpenBlocks(stream);
                stream.push(new AssistantMessageEvent.Error(StopReason.ABORTED, acc.snapshot(StopReason.ABORTED, "Request aborted")));
                return;
            }
            if (rawLine == null) {
                continue;
            }
            String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            if (!line.startsWith("data:")) {
                continue;
            }
            String payload = line.substring(5).trim();
            if (payload.isEmpty()) {
                continue;
            }
            if ("[DONE]".equals(payload)) {
                break;
            }

            Map<String, Object> chunk = PiJson.parseObject(payload);
            acc.applyUsage(chunk.get("usage"));

            Object choicesObj = chunk.get("choices");
            if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()) {
                continue;
            }
            if (!(choices.get(0) instanceof Map<?, ?> choice)) {
                continue;
            }

            Object finishObj = choice.get("finish_reason");
            if (finishObj instanceof String finishStr && !finishStr.isBlank()) {
                acc.finishReason = mapFinishReason(finishStr);
            }

            if (choice.get("delta") instanceof Map<?, ?> delta) {
                Object reasoningObj = delta.get("reasoning_content");
                if (reasoningObj instanceof String rDelta && !rDelta.isEmpty()) {
                    acc.appendThinking(rDelta, stream);
                }
                Object contentObj = delta.get("content");
                if (contentObj instanceof String tDelta && !tDelta.isEmpty()) {
                    acc.appendText(tDelta, stream);
                }
                Object toolCallsObj = delta.get("tool_calls");
                if (toolCallsObj instanceof List<?> tcList) {
                    for (Object item : tcList) {
                        if (item instanceof Map<?, ?> tcMap) {
                            acc.appendToolCallDelta(tcMap, stream);
                        }
                    }
                }
            }
        }

        acc.finishOpenBlocks(stream);
        StopReason stop = acc.hasToolCalls() && acc.finishReason == StopReason.STOP
                ? StopReason.TOOL_USE
                : acc.finishReason;
        Message.AssistantMessage finalMessage = acc.snapshot(stop);
        stream.push(new AssistantMessageEvent.Done(stop, finalMessage));
    }

    static Map<String, Object> buildRequestBody(Model model, Context.TranscriptContext context, StreamOptions options) {
        Context.ResolvedTranscript resolved = context.resolve();
        List<Map<String, Object>> wireMessages = new ArrayList<>();
        if (!resolved.systemPrompt().isBlank()) {
            wireMessages.add(Map.of("role", "system", "content", resolved.systemPrompt()));
        }
        for (Message msg : resolved.conversationalMessages()) {
            wireMessages.addAll(toWireMessages(msg));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.id());
        body.put("messages", wireMessages);
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));

        if (!resolved.tools().isEmpty()) {
            List<Map<String, Object>> wireTools = new ArrayList<>();
            for (ToolDefinition tool : resolved.tools()) {
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", tool.name());
                fn.put("description", tool.description());
                fn.put("parameters", tool.parameters());
                wireTools.add(Map.of("type", "function", "function", fn));
            }
            body.put("tools", wireTools);
        }
        if (options.maxTokens() != null) {
            body.put("max_tokens", options.maxTokens());
        } else if (model.maxTokens() > 0) {
            body.put("max_tokens", model.maxTokens());
        }
        if (options.temperature() != null) {
            body.put("temperature", options.temperature());
        }
        if (options.reasoning() != null && options.reasoning() != ThinkingLevel.OFF) {
            body.put("reasoning_effort", options.reasoning().wireValue());
        }
        return body;
    }

    private static List<Map<String, Object>> toWireMessages(Message msg) {
        if (msg instanceof Message.UserMessage user) {
            return List.of(Map.of("role", "user", "content", user.textContent()));
        }
        if (msg instanceof Message.AssistantMessage asst) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "assistant");
            String text = asst.textContent();
            m.put("content", text.isEmpty() ? null : text);
            List<ContentBlock.ToolCall> calls = asst.toolCalls();
            if (!calls.isEmpty()) {
                List<Map<String, Object>> wireCalls = new ArrayList<>();
                for (ContentBlock.ToolCall call : calls) {
                    wireCalls.add(Map.of(
                            "id", call.id(),
                            "type", "function",
                            "function", Map.of(
                                    "name", call.name(),
                                    "arguments", PiJson.stringify(call.arguments())
                            )
                    ));
                }
                m.put("tool_calls", wireCalls);
            }
            return List.of(m);
        }
        if (msg instanceof Message.ToolResultMessage tr) {
            return List.of(Map.of(
                    "role", "tool",
                    "tool_call_id", tr.toolCallId(),
                    "content", tr.textContent()
            ));
        }
        return List.of();
    }

    static String resolveEndpoint(String baseUrl) {
        String trimmed = baseUrl == null ? "https://api.openai.com/v1" : baseUrl.replaceAll("/+$", "");
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }

    private static StopReason mapFinishReason(String finish) {
        return switch (finish) {
            case "tool_calls" -> StopReason.TOOL_USE;
            case "length" -> StopReason.LENGTH;
            case "content_filter" -> StopReason.ERROR;
            default -> StopReason.STOP;
        };
    }

    private static void emitTerminalError(
            AssistantMessageEventStream stream,
            Model model,
            StopReason reason,
            String errorMessage,
            long startedAt
    ) {
        Message.AssistantMessage errMsg = new Message.AssistantMessage(
                List.of(),
                model.api(),
                model.provider(),
                model.id(),
                Usage.ZERO,
                reason,
                errorMessage,
                startedAt,
                null
        );
        stream.push(new AssistantMessageEvent.Error(reason, errMsg));
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static final class Accumulator {
        private final Model model;
        private final long startedAt;
        private final List<ContentBlock> blocks = new ArrayList<>();
        private final StringBuilder thinkingBuf = new StringBuilder();
        private final StringBuilder textBuf = new StringBuilder();
        private int thinkingIndex = -1;
        private int textIndex = -1;
        private final Map<Integer, ToolCallAcc> toolCallsByIndex = new LinkedHashMap<>();
        private Usage usage = Usage.ZERO;
        private StopReason finishReason = StopReason.STOP;

        Accumulator(Model model, long startedAt) {
            this.model = model;
            this.startedAt = startedAt;
        }

        void appendThinking(String delta, AssistantMessageEventStream stream) {
            if (thinkingIndex < 0) {
                thinkingIndex = blocks.size();
                blocks.add(new ContentBlock.ThinkingContent(""));
                stream.push(new AssistantMessageEvent.ThinkingStart(thinkingIndex, snapshot(StopReason.PENDING)));
            }
            thinkingBuf.append(delta);
            blocks.set(thinkingIndex, new ContentBlock.ThinkingContent(thinkingBuf.toString()));
            stream.push(new AssistantMessageEvent.ThinkingDelta(thinkingIndex, delta, snapshot(StopReason.PENDING)));
        }

        void appendText(String delta, AssistantMessageEventStream stream) {
            closeThinkingIfOpen(stream);
            if (textIndex < 0) {
                textIndex = blocks.size();
                blocks.add(new ContentBlock.TextContent(""));
                stream.push(new AssistantMessageEvent.TextStart(textIndex, snapshot(StopReason.PENDING)));
            }
            textBuf.append(delta);
            blocks.set(textIndex, new ContentBlock.TextContent(textBuf.toString()));
            stream.push(new AssistantMessageEvent.TextDelta(textIndex, delta, snapshot(StopReason.PENDING)));
        }

        void appendToolCallDelta(Map<?, ?> tcMap, AssistantMessageEventStream stream) {
            closeThinkingIfOpen(stream);
            closeTextIfOpen(stream);
            int wireIndex = tcMap.get("index") instanceof Number n ? n.intValue() : 0;
            ToolCallAcc tc = toolCallsByIndex.get(wireIndex);
            if (tc == null) {
                int contentIdx = blocks.size();
                String id = tcMap.get("id") instanceof String s ? s : "call_" + wireIndex;
                tc = new ToolCallAcc(contentIdx, id);
                toolCallsByIndex.put(wireIndex, tc);
                blocks.add(new ContentBlock.ToolCall(tc.id, "", Map.of()));
                stream.push(new AssistantMessageEvent.ToolCallStart(contentIdx, snapshot(StopReason.PENDING)));
            } else if (tcMap.get("id") instanceof String id && !id.isBlank()) {
                tc.id = id;
            }
            if (tcMap.get("function") instanceof Map<?, ?> fn) {
                if (fn.get("name") instanceof String name && !name.isEmpty()) {
                    tc.name.append(name);
                }
                if (fn.get("arguments") instanceof String argDelta && !argDelta.isEmpty()) {
                    tc.argsBuf.append(argDelta);
                    blocks.set(tc.contentIndex, tc.toPartialBlock());
                    stream.push(new AssistantMessageEvent.ToolCallDelta(tc.contentIndex, argDelta, snapshot(StopReason.PENDING)));
                }
            }
        }

        void finishOpenBlocks(AssistantMessageEventStream stream) {
            closeThinkingIfOpen(stream);
            closeTextIfOpen(stream);
            for (ToolCallAcc tc : toolCallsByIndex.values()) {
                if (!tc.closed) {
                    tc.closed = true;
                    ContentBlock.ToolCall finalBlock = tc.toFinalBlock();
                    blocks.set(tc.contentIndex, finalBlock);
                    stream.push(new AssistantMessageEvent.ToolCallEnd(tc.contentIndex, finalBlock, snapshot(StopReason.PENDING)));
                }
            }
        }

        boolean hasToolCalls() {
            return !toolCallsByIndex.isEmpty();
        }

        void applyUsage(Object usageObj) {
            if (!(usageObj instanceof Map<?, ?> u)) {
                return;
            }
            long input = u.get("prompt_tokens") instanceof Number n ? n.longValue() : 0L;
            long output = u.get("completion_tokens") instanceof Number n ? n.longValue() : 0L;
            long total = u.get("total_tokens") instanceof Number n ? n.longValue() : (input + output);
            this.usage = new Usage(input, output, 0L, 0L, total);
        }

        Message.AssistantMessage snapshot(StopReason stop) {
            return snapshot(stop, null);
        }

        Message.AssistantMessage snapshot(StopReason stop, String errorMessage) {
            return new Message.AssistantMessage(
                    List.copyOf(blocks),
                    model.api(),
                    model.provider(),
                    model.id(),
                    usage,
                    stop,
                    errorMessage,
                    startedAt,
                    null
            );
        }

        private void closeThinkingIfOpen(AssistantMessageEventStream stream) {
            if (thinkingIndex >= 0 && !thinkingClosed) {
                thinkingClosed = true;
                stream.push(new AssistantMessageEvent.ThinkingEnd(thinkingIndex, thinkingBuf.toString(), snapshot(StopReason.PENDING)));
            }
        }

        private void closeTextIfOpen(AssistantMessageEventStream stream) {
            if (textIndex >= 0 && !textClosed) {
                textClosed = true;
                stream.push(new AssistantMessageEvent.TextEnd(textIndex, textBuf.toString(), snapshot(StopReason.PENDING)));
            }
        }

        private boolean thinkingClosed = false;
        private boolean textClosed = false;
    }

    private static final class ToolCallAcc {
        final int contentIndex;
        String id;
        final StringBuilder name = new StringBuilder();
        final StringBuilder argsBuf = new StringBuilder();
        boolean closed = false;

        ToolCallAcc(int contentIndex, String id) {
            this.contentIndex = contentIndex;
            this.id = id;
        }

        ContentBlock.ToolCall toPartialBlock() {
            return new ContentBlock.ToolCall(id, name.toString(), Map.of());
        }

        ContentBlock.ToolCall toFinalBlock() {
            String rawArgs = argsBuf.toString().trim();
            if (rawArgs.isEmpty()) {
                return new ContentBlock.ToolCall(id, name.toString(), Map.of(), null);
            }
            try {
                Map<String, Object> parsed = PiJson.parseObject(rawArgs);
                return new ContentBlock.ToolCall(id, name.toString(), parsed, null);
            } catch (Exception e) {
                return new ContentBlock.ToolCall(id, name.toString(), Map.of(),
                        "Invalid tool call JSON arguments: " + e.getMessage() + " (raw: " + rawArgs + ")");
            }
        }
    }
}
