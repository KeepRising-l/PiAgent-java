package com.pi.agent.loop;

import com.pi.agent.model.AgentContext;
import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.agent.model.ToolExecutionMode;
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
import com.pi.ai.stream.EventStream;
import com.pi.ai.stream.StreamFunction;
import com.pi.ai.stream.StreamOptions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Core two-level agent loop mirroring Pi's packages/agent/src/agent-loop.ts:
 * - Outer loop: drains follow-up messages after the agent would otherwise stop
 * - Inner loop: runs assistant turns, tool executions (sequential/parallel), and steering injection
 */
public final class AgentLoop {

    private static final ExecutorService LOOP_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pi-agent-loop");
        t.setDaemon(true);
        return t;
    });

    private static final ExecutorService TOOL_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pi-agent-tool");
        t.setDaemon(true);
        return t;
    });

    private AgentLoop() {
    }

    public static EventStream<AgentEvent, List<AgentMessage>> agentLoop(
            List<AgentMessage> prompts,
            AgentContext context,
            AgentLoopConfig config,
            CancellationToken signal,
            StreamFunction streamFn
    ) {
        EventStream<AgentEvent, List<AgentMessage>> stream = createAgentStream();
        LOOP_EXECUTOR.submit(() -> {
            List<AgentMessage> result = runAgentLoop(prompts, context, config, stream::push, signal, streamFn);
            stream.end(result);
        });
        return stream;
    }

    public static EventStream<AgentEvent, List<AgentMessage>> agentLoopContinue(
            AgentContext context,
            AgentLoopConfig config,
            CancellationToken signal,
            StreamFunction streamFn
    ) {
        if (context.messages().isEmpty()) {
            throw new IllegalArgumentException("Cannot continue: no messages in context");
        }
        AgentMessage last = context.messages().get(context.messages().size() - 1);
        if (last instanceof AgentMessage.LlmMessage llm && llm.message() instanceof Message.AssistantMessage) {
            throw new IllegalArgumentException("Cannot continue from message role: assistant");
        }
        EventStream<AgentEvent, List<AgentMessage>> stream = createAgentStream();
        LOOP_EXECUTOR.submit(() -> {
            List<AgentMessage> result = runAgentLoopContinue(context, config, stream::push, signal, streamFn);
            stream.end(result);
        });
        return stream;
    }

    public static List<AgentMessage> runAgentLoop(
            List<AgentMessage> prompts,
            AgentContext context,
            AgentLoopConfig config,
            Consumer<AgentEvent> emit,
            CancellationToken signal,
            StreamFunction streamFn
    ) {
        List<AgentMessage> initialMessages = declareToolChanges(context, prompts);
        List<AgentMessage> newMessages = new ArrayList<>(initialMessages);
        List<AgentMessage> combined = new ArrayList<>(context.messages());
        combined.addAll(initialMessages);
        AgentContext currentContext = new AgentContext(combined, context.tools());

        emit.accept(new AgentEvent.AgentStart());
        emit.accept(new AgentEvent.TurnStart());
        for (AgentMessage msg : initialMessages) {
            emit.accept(new AgentEvent.MessageStart(msg));
            emit.accept(new AgentEvent.MessageEnd(msg));
        }

        runLoop(currentContext, newMessages, config, signal, emit, streamFn);
        return List.copyOf(newMessages);
    }

    public static List<AgentMessage> runAgentLoopContinue(
            AgentContext context,
            AgentLoopConfig config,
            Consumer<AgentEvent> emit,
            CancellationToken signal,
            StreamFunction streamFn
    ) {
        List<AgentMessage> newMessages = new ArrayList<>();
        AgentContext currentContext = new AgentContext(context.messages(), context.tools());

        emit.accept(new AgentEvent.AgentStart());
        emit.accept(new AgentEvent.TurnStart());
        runLoop(currentContext, newMessages, config, signal, emit, streamFn);
        return List.copyOf(newMessages);
    }

    private static EventStream<AgentEvent, List<AgentMessage>> createAgentStream() {
        return new EventStream<>(
                event -> event instanceof AgentEvent.AgentEnd,
                event -> event instanceof AgentEvent.AgentEnd end ? end.messages() : List.of()
        );
    }

    private static void runLoop(
            AgentContext initialContext,
            List<AgentMessage> newMessages,
            AgentLoopConfig initialConfig,
            CancellationToken signal,
            Consumer<AgentEvent> emit,
            StreamFunction streamFn
    ) {
        AgentContext currentContext = initialContext;
        AgentLoopConfig config = initialConfig;
        AgentHooks.TurnContext lastCompletedTurn = null;
        boolean explicitContinuation = false;
        List<AgentMessage> pendingMessages = safeDrain(config.getSteeringMessages());

        // Outer loop: continues when queued follow-up messages arrive after agent would stop
        while (true) {
            boolean hasMoreToolCalls = true;

            // Inner loop: process tool calls and steering messages
            while (hasMoreToolCalls || !pendingMessages.isEmpty()) {
                List<AgentMessage> preparedMessages = List.of();
                if (lastCompletedTurn != null) {
                    if (config.prepareNextTurn() != null) {
                        AgentHooks.LoopTurnUpdate update = config.prepareNextTurn().onPrepareNextTurn(lastCompletedTurn);
                        if (update != null) {
                            if (update.context() != null) {
                                currentContext = update.context();
                            }
                            if (update.messages() != null) {
                                preparedMessages = update.messages();
                            }
                            config = applyUpdate(config, update.model(), update.thinkingLevel());
                        }
                    }
                    if (pendingMessages.isEmpty()) {
                        pendingMessages = safeDrain(config.getSteeringMessages());
                    }
                    emit.accept(new AgentEvent.TurnStart());
                }

                List<AgentMessage> batchToAppend = new ArrayList<>(preparedMessages);
                batchToAppend.addAll(pendingMessages);
                for (AgentMessage msg : declareToolChanges(currentContext, batchToAppend)) {
                    emit.accept(new AgentEvent.MessageStart(msg));
                    emit.accept(new AgentEvent.MessageEnd(msg));
                    currentContext.messages().add(msg);
                    newMessages.add(msg);
                }
                pendingMessages = List.of();

                Message.AssistantMessage assistantMsg = streamAssistantResponse(
                        currentContext, config, signal, emit, streamFn
                );
                AgentMessage wrappedAssistant = AgentMessage.of(assistantMsg);
                newMessages.add(wrappedAssistant);

                if (assistantMsg.stopReason() == StopReason.ERROR || assistantMsg.stopReason() == StopReason.ABORTED) {
                    lastCompletedTurn = new AgentHooks.TurnContext(
                            assistantMsg, List.of(), currentContext, List.copyOf(newMessages)
                    );
                    if (config.finishTurn() != null) {
                        config.finishTurn().onFinishTurn(lastCompletedTurn);
                    }
                    emit.accept(new AgentEvent.TurnEnd(wrappedAssistant, List.of()));
                    emit.accept(new AgentEvent.AgentEnd(List.copyOf(newMessages)));
                    return;
                }

                List<ContentBlock.ToolCall> toolCalls = assistantMsg.toolCalls();
                List<Message.ToolResultMessage> toolResults = new ArrayList<>();
                hasMoreToolCalls = false;

                if (!toolCalls.isEmpty()) {
                    ExecutedBatch executedBatch = assistantMsg.stopReason() == StopReason.LENGTH
                            ? failTruncatedToolCalls(toolCalls, emit)
                            : executeToolCalls(currentContext, assistantMsg, config, signal, emit);
                    toolResults.addAll(executedBatch.messages());
                    hasMoreToolCalls = !executedBatch.terminate();

                    for (Message.ToolResultMessage tr : toolResults) {
                        AgentMessage wrappedResult = AgentMessage.of(tr);
                        currentContext.messages().add(wrappedResult);
                        newMessages.add(wrappedResult);
                    }
                }

                lastCompletedTurn = new AgentHooks.TurnContext(
                        assistantMsg, List.copyOf(toolResults), currentContext, List.copyOf(newMessages)
                );
                AgentHooks.TurnDecision decision = config.finishTurn() != null
                        ? config.finishTurn().onFinishTurn(lastCompletedTurn)
                        : AgentHooks.TurnDecision.NORMAL;
                emit.accept(new AgentEvent.TurnEnd(wrappedAssistant, List.copyOf(toolResults)));

                if (decision == AgentHooks.TurnDecision.END) {
                    emit.accept(new AgentEvent.AgentEnd(List.copyOf(newMessages)));
                    return;
                }

                explicitContinuation = decision == AgentHooks.TurnDecision.CONTINUE;
                pendingMessages = safeDrain(config.getSteeringMessages());
                if (hasMoreToolCalls || !pendingMessages.isEmpty()) {
                    explicitContinuation = false;
                }
            }

            List<AgentMessage> followUpMessages = safeDrain(config.getFollowUpMessages());
            if (!followUpMessages.isEmpty()) {
                explicitContinuation = false;
                pendingMessages = followUpMessages;
                continue;
            }

            if (explicitContinuation) {
                explicitContinuation = false;
                continue;
            }

            break;
        }

        emit.accept(new AgentEvent.AgentEnd(List.copyOf(newMessages)));
    }

    private static Message.AssistantMessage streamAssistantResponse(
            AgentContext context,
            AgentLoopConfig config,
            CancellationToken signal,
            Consumer<AgentEvent> emit,
            StreamFunction streamFn
    ) {
        List<AgentMessage> transformed = config.transformContext() != null
                ? config.transformContext().apply(List.copyOf(context.messages()))
                : List.copyOf(context.messages());
        List<Message> llmMessages = config.convertToLlm().apply(transformed);
        Context.TranscriptContext transcript = new Context(null, llmMessages, List.of()).normalize();

        String apiKey = config.apiKeyResolver() != null
                ? config.apiKeyResolver().apply(config.model().provider())
                : null;
        StreamOptions options = new StreamOptions(apiKey, config.reasoning(), signal, null, null);

        AssistantMessageEventStream responseStream = streamFn.stream(config.model(), transcript, options);
        AgentMessage partialWrapped = null;

        for (AssistantMessageEvent event : responseStream) {
            if (event instanceof AssistantMessageEvent.Start start) {
                partialWrapped = AgentMessage.of(start.partial());
                emit.accept(new AgentEvent.MessageStart(partialWrapped));
            } else if (event instanceof AssistantMessageEvent.Done done) {
                Message.AssistantMessage finalMsg = done.message();
                AgentMessage wrappedFinal = AgentMessage.of(finalMsg);
                if (partialWrapped == null) {
                    emit.accept(new AgentEvent.MessageStart(wrappedFinal));
                }
                context.messages().add(wrappedFinal);
                emit.accept(new AgentEvent.MessageEnd(wrappedFinal));
                return finalMsg;
            } else if (event instanceof AssistantMessageEvent.Error err) {
                Message.AssistantMessage errMsg = err.error();
                AgentMessage wrappedErr = AgentMessage.of(errMsg);
                if (partialWrapped == null) {
                    emit.accept(new AgentEvent.MessageStart(wrappedErr));
                }
                context.messages().add(wrappedErr);
                emit.accept(new AgentEvent.MessageEnd(wrappedErr));
                return errMsg;
            } else {
                Message.AssistantMessage partial = extractPartial(event);
                if (partial != null) {
                    partialWrapped = AgentMessage.of(partial);
                    emit.accept(new AgentEvent.MessageUpdate(partialWrapped, event));
                }
            }
        }

        Message.AssistantMessage fallback = responseStream.result().getNow(new Message.AssistantMessage(
                List.of(), config.model().api(), config.model().provider(), config.model().id(),
                Usage.ZERO, StopReason.ERROR, "Stream ended without terminal event", System.currentTimeMillis(), null
        ));
        AgentMessage wrapped = AgentMessage.of(fallback);
        context.messages().add(wrapped);
        emit.accept(new AgentEvent.MessageEnd(wrapped));
        return fallback;
    }

    private static ExecutedBatch failTruncatedToolCalls(
            List<ContentBlock.ToolCall> toolCalls,
            Consumer<AgentEvent> emit
    ) {
        List<Message.ToolResultMessage> results = new ArrayList<>();
        for (ContentBlock.ToolCall tc : toolCalls) {
            emit.accept(new AgentEvent.ToolExecutionStart(tc.id(), tc.name(), tc.arguments()));
            AgentToolResult errorRes = AgentToolResult.error("Tool call arguments were truncated because output hit max_tokens limit.");
            emit.accept(new AgentEvent.ToolExecutionEnd(tc.id(), tc.name(), errorRes, true, 0L));
            Message.ToolResultMessage trMsg = toToolResultMessage(tc, errorRes, 0L);
            emitMessageLifecycle(trMsg, emit);
            results.add(trMsg);
        }
        return new ExecutedBatch(results, false);
    }

    private static ExecutedBatch executeToolCalls(
            AgentContext context,
            Message.AssistantMessage assistantMessage,
            AgentLoopConfig config,
            CancellationToken signal,
            Consumer<AgentEvent> emit
    ) {
        List<ContentBlock.ToolCall> toolCalls = assistantMessage.toolCalls();
        Map<String, AgentTool> toolsByName = new LinkedHashMap<>();
        for (AgentTool tool : context.tools()) {
            toolsByName.put(tool.name(), tool);
        }

        if (config.toolExecutionMode() == ToolExecutionMode.SEQUENTIAL) {
            return executeSequential(toolCalls, toolsByName, context, assistantMessage, config, signal, emit);
        }
        return executeParallel(toolCalls, toolsByName, context, assistantMessage, config, signal, emit);
    }

    private static ExecutedBatch executeSequential(
            List<ContentBlock.ToolCall> toolCalls,
            Map<String, AgentTool> toolsByName,
            AgentContext context,
            Message.AssistantMessage assistantMessage,
            AgentLoopConfig config,
            CancellationToken signal,
            Consumer<AgentEvent> emit
    ) {
        List<Message.ToolResultMessage> messages = new ArrayList<>();
        boolean allTerminate = !toolCalls.isEmpty();

        for (ContentBlock.ToolCall tc : toolCalls) {
            PreparedCall prepared = prepareCall(tc, toolsByName, context, assistantMessage, config, emit);
            if (prepared.immediateResult != null) {
                FinalizedCall finalized = finalizeCall(prepared.immediateResult, assistantMessage, context, config, emit);
                messages.add(finalized.message);
                allTerminate &= finalized.terminate;
                continue;
            }
            ExecutedCall executed = runPreparedCall(prepared, signal, emit);
            FinalizedCall finalized = finalizeCall(executed, assistantMessage, context, config, emit);
            messages.add(finalized.message);
            allTerminate &= finalized.terminate;
        }
        return new ExecutedBatch(messages, allTerminate);
    }

    private static ExecutedBatch executeParallel(
            List<ContentBlock.ToolCall> toolCalls,
            Map<String, AgentTool> toolsByName,
            AgentContext context,
            Message.AssistantMessage assistantMessage,
            AgentLoopConfig config,
            CancellationToken signal,
            Consumer<AgentEvent> emit
    ) {
        // Preflight sequentially so beforeToolCall hooks run deterministically in source order
        List<PreparedCall> preparedCalls = new ArrayList<>(toolCalls.size());
        for (ContentBlock.ToolCall tc : toolCalls) {
            preparedCalls.add(prepareCall(tc, toolsByName, context, assistantMessage, config, emit));
        }

        FinalizedCall[] finalizedBySourceOrder = new FinalizedCall[toolCalls.size()];
        List<CompletableFuture<Void>> futures = new ArrayList<>();

        for (int i = 0; i < preparedCalls.size(); i++) {
            final int idx = i;
            PreparedCall prepared = preparedCalls.get(i);
            if (prepared.immediateResult != null) {
                finalizedBySourceOrder[idx] = finalizeCall(prepared.immediateResult, assistantMessage, context, config, emit);
            } else if (prepared.tool.executionMode() == ToolExecutionMode.SEQUENTIAL) {
                // Sequential-only tools wait for active parallel calls first
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
                futures.clear();
                ExecutedCall executed = runPreparedCall(prepared, signal, emit);
                finalizedBySourceOrder[idx] = finalizeCall(executed, assistantMessage, context, config, emit);
            } else {
                CompletableFuture<Void> f = CompletableFuture.runAsync(() -> {
                    ExecutedCall executed = runPreparedCall(prepared, signal, emit);
                    finalizedBySourceOrder[idx] = finalizeCall(executed, assistantMessage, context, config, emit);
                }, TOOL_EXECUTOR);
                futures.add(f);
            }
        }

        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

        // Emit ToolResultMessage entries strictly in assistant source order
        List<Message.ToolResultMessage> orderedResults = new ArrayList<>(toolCalls.size());
        boolean allTerminate = !toolCalls.isEmpty();
        for (FinalizedCall finalized : finalizedBySourceOrder) {
            emitMessageLifecycle(finalized.message, emit);
            orderedResults.add(finalized.message);
            allTerminate &= finalized.terminate;
        }
        return new ExecutedBatch(orderedResults, allTerminate);
    }

    private static PreparedCall prepareCall(
            ContentBlock.ToolCall tc,
            Map<String, AgentTool> toolsByName,
            AgentContext context,
            Message.AssistantMessage assistantMessage,
            AgentLoopConfig config,
            Consumer<AgentEvent> emit
    ) {
        emit.accept(new AgentEvent.ToolExecutionStart(tc.id(), tc.name(), tc.arguments()));

        if (tc.argumentsError() != null) {
            return PreparedCall.immediate(new ExecutedCall(
                    tc, AgentToolResult.error(tc.argumentsError()), 0L
            ));
        }

        AgentTool tool = toolsByName.get(tc.name());
        if (tool == null) {
            return PreparedCall.immediate(new ExecutedCall(
                    tc, AgentToolResult.error("Tool " + tc.name() + " not found"), 0L
            ));
        }

        if (config.beforeToolCall() != null) {
            AgentHooks.BeforeToolCallResult verdict = config.beforeToolCall().onBeforeToolCall(
                    new AgentHooks.BeforeToolCallContext(assistantMessage, tc, tc.arguments(), context)
            );
            if (verdict != null && verdict.block()) {
                String reason = (verdict.reason() != null && !verdict.reason().isBlank())
                        ? verdict.reason()
                        : "Tool execution was blocked";
                AgentToolResult blockedResult = new AgentToolResult(
                        List.of(new ContentBlock.TextContent(reason)),
                        null,
                        true,
                        verdict.terminate()
                );
                return PreparedCall.immediate(new ExecutedCall(tc, blockedResult, 0L));
            }
        }
        return new PreparedCall(tc, tool, null);
    }

    private static ExecutedCall runPreparedCall(
            PreparedCall prepared,
            CancellationToken signal,
            Consumer<AgentEvent> emit
    ) {
        ContentBlock.ToolCall tc = prepared.toolCall;
        long startNanos = System.nanoTime();
        try {
            AgentToolResult result = prepared.tool.execute(
                    tc.id(),
                    tc.arguments(),
                    signal,
                    partial -> emit.accept(new AgentEvent.ToolExecutionUpdate(tc.id(), tc.name(), tc.arguments(), partial))
            );
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            return new ExecutedCall(tc, result == null ? AgentToolResult.text("") : result, durationMs);
        } catch (Exception e) {
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return new ExecutedCall(tc, AgentToolResult.error(msg), durationMs);
        }
    }

    private static FinalizedCall finalizeCall(
            ExecutedCall executed,
            Message.AssistantMessage assistantMessage,
            AgentContext context,
            AgentLoopConfig config,
            Consumer<AgentEvent> emit
    ) {
        AgentToolResult finalResult = executed.result;
        if (config.afterToolCall() != null) {
            AgentToolResult overridden = config.afterToolCall().onAfterToolCall(
                    new AgentHooks.AfterToolCallContext(
                            assistantMessage,
                            executed.toolCall,
                            executed.toolCall.arguments(),
                            executed.result,
                            context
                    )
            );
            if (overridden != null) {
                finalResult = overridden;
            }
        }
        synchronized (emit) {
            emit.accept(new AgentEvent.ToolExecutionEnd(
                    executed.toolCall.id(),
                    executed.toolCall.name(),
                    finalResult,
                    finalResult.isError(),
                    executed.durationMs
            ));
        }
        Message.ToolResultMessage trMsg = toToolResultMessage(executed.toolCall, finalResult, executed.durationMs);
        if (config.toolExecutionMode() == ToolExecutionMode.SEQUENTIAL) {
            emitMessageLifecycle(trMsg, emit);
        }
        return new FinalizedCall(trMsg, finalResult.terminate());
    }

    private static void emitMessageLifecycle(Message.ToolResultMessage trMsg, Consumer<AgentEvent> emit) {
        AgentMessage wrapped = AgentMessage.of(trMsg);
        emit.accept(new AgentEvent.MessageStart(wrapped));
        emit.accept(new AgentEvent.MessageEnd(wrapped));
    }

    private static Message.ToolResultMessage toToolResultMessage(
            ContentBlock.ToolCall tc,
            AgentToolResult result,
            long durationMs
    ) {
        return new Message.ToolResultMessage(
                tc.id(),
                tc.name(),
                result.content(),
                result.details(),
                result.isError(),
                System.currentTimeMillis(),
                durationMs
        );
    }

    /**
     * Announces tool loadout additions/removals into the transcript via SystemMessage
     * when context.tools() differs from what the transcript has already declared.
     */
    static List<AgentMessage> declareToolChanges(AgentContext context, List<AgentMessage> messages) {
        Map<String, ToolDefinition> declared = new LinkedHashMap<>();
        for (AgentMessage msg : context.messages()) {
            if (msg instanceof AgentMessage.LlmMessage llm && llm.message() instanceof Message.SystemMessage sys) {
                if (sys.toolsAdded() != null) {
                    for (ToolDefinition def : sys.toolsAdded()) {
                        declared.put(def.name(), def);
                    }
                }
                if (sys.toolsRemoved() != null) {
                    for (String name : sys.toolsRemoved()) {
                        declared.remove(name);
                    }
                }
            }
        }
        Map<String, ToolDefinition> current = new LinkedHashMap<>();
        for (AgentTool tool : context.tools()) {
            current.put(tool.name(), tool.toDefinition());
        }

        List<ToolDefinition> added = new ArrayList<>();
        for (Map.Entry<String, ToolDefinition> entry : current.entrySet()) {
            if (!Objects.equals(declared.get(entry.getKey()), entry.getValue())) {
                added.add(entry.getValue());
            }
        }
        List<String> removed = new ArrayList<>();
        for (String name : declared.keySet()) {
            if (!current.containsKey(name)) {
                removed.add(name);
            }
        }

        if (added.isEmpty() && removed.isEmpty()) {
            return messages;
        }
        List<AgentMessage> out = new ArrayList<>(messages.size() + 1);
        out.add(AgentMessage.of(new Message.SystemMessage(null, added, removed, System.currentTimeMillis())));
        out.addAll(messages);
        return out;
    }

    private static List<AgentMessage> safeDrain(java.util.function.Supplier<List<AgentMessage>> supplier) {
        if (supplier == null) {
            return List.of();
        }
        List<AgentMessage> items = supplier.get();
        return items == null ? List.of() : items;
    }

    private static AgentLoopConfig applyUpdate(AgentLoopConfig base, Model model, ThinkingLevel thinking) {
        if (model == null && thinking == null) {
            return base;
        }
        return new AgentLoopConfig(
                model != null ? model : base.model(),
                thinking != null ? thinking : base.reasoning(),
                base.apiKeyResolver(),
                base.convertToLlm(),
                base.transformContext(),
                base.toolExecutionMode(),
                base.getSteeringMessages(),
                base.getFollowUpMessages(),
                base.beforeToolCall(),
                base.afterToolCall(),
                base.prepareNextTurn(),
                base.finishTurn()
        );
    }

    private static Message.AssistantMessage extractPartial(AssistantMessageEvent event) {
        if (event instanceof AssistantMessageEvent.TextStart e) return e.partial();
        if (event instanceof AssistantMessageEvent.TextDelta e) return e.partial();
        if (event instanceof AssistantMessageEvent.TextEnd e) return e.partial();
        if (event instanceof AssistantMessageEvent.ThinkingStart e) return e.partial();
        if (event instanceof AssistantMessageEvent.ThinkingDelta e) return e.partial();
        if (event instanceof AssistantMessageEvent.ThinkingEnd e) return e.partial();
        if (event instanceof AssistantMessageEvent.ToolCallStart e) return e.partial();
        if (event instanceof AssistantMessageEvent.ToolCallDelta e) return e.partial();
        if (event instanceof AssistantMessageEvent.ToolCallEnd e) return e.partial();
        return null;
    }

    private record ExecutedBatch(List<Message.ToolResultMessage> messages, boolean terminate) {
    }

    private record PreparedCall(ContentBlock.ToolCall toolCall, AgentTool tool, ExecutedCall immediateResult) {
        static PreparedCall immediate(ExecutedCall result) {
            return new PreparedCall(result.toolCall(), null, result);
        }
    }

    private record ExecutedCall(ContentBlock.ToolCall toolCall, AgentToolResult result, long durationMs) {
    }

    private record FinalizedCall(Message.ToolResultMessage message, boolean terminate) {
    }
}
