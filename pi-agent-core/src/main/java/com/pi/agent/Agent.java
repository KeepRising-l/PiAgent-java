package com.pi.agent;

import com.pi.agent.loop.AgentHooks;
import com.pi.agent.loop.AgentLoop;
import com.pi.agent.loop.AgentLoopConfig;
import com.pi.agent.model.AgentContext;
import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.QueueMode;
import com.pi.agent.model.ToolExecutionMode;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.ThinkingLevel;
import com.pi.ai.stream.CancellationToken;
import com.pi.ai.stream.StreamFunction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Stateful Agent runtime managing state, steering/follow-up queues, abort control,
 * and subscriber event delivery (mirroring Pi's packages/agent/src/agent.ts).
 */
public final class Agent {

    private final List<Consumer<AgentEvent>> listeners = new CopyOnWriteArrayList<>();
    private final Deque<AgentMessage> steeringQueue = new ArrayDeque<>();
    private final Deque<AgentMessage> followUpQueue = new ArrayDeque<>();

    private volatile Model model;
    private volatile ThinkingLevel thinkingLevel;
    private volatile ToolExecutionMode toolExecutionMode = ToolExecutionMode.PARALLEL;
    private volatile QueueMode steeringMode = QueueMode.ONE_AT_A_TIME;
    private volatile QueueMode followUpMode = QueueMode.ONE_AT_A_TIME;
    private volatile StreamFunction streamFn;

    private volatile Function<String, String> apiKeyResolver;
    private volatile Function<List<AgentMessage>, List<Message>> convertToLlm = AgentLoopConfig::defaultConvertToLlm;
    private volatile Function<List<AgentMessage>, List<AgentMessage>> transformContext;
    private volatile AgentHooks.BeforeToolCall beforeToolCall;
    private volatile AgentHooks.AfterToolCall afterToolCall;
    private volatile AgentHooks.PrepareNextTurn prepareNextTurn;
    private volatile AgentHooks.FinishTurn finishTurn;

    private final List<AgentMessage> messages = Collections.synchronizedList(new ArrayList<>());
    private volatile List<AgentTool> tools = List.of();
    private volatile boolean isStreaming = false;
    private volatile AgentMessage streamingMessage;
    private final Set<String> pendingToolCalls = Collections.synchronizedSet(new LinkedHashSet<>());
    private volatile String errorMessage;

    private volatile CancellationToken activeSignal;
    private volatile CompletableFuture<Void> runningFuture;

    public Agent(Model model, StreamFunction streamFn) {
        this.model = model;
        this.thinkingLevel = ThinkingLevel.OFF;
        this.streamFn = streamFn;
    }

    public Runnable subscribe(Consumer<AgentEvent> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    public void setSystemPrompt(String systemPrompt) {
        synchronized (messages) {
            List<com.pi.ai.model.ToolDefinition> defs = tools.stream().map(AgentTool::toDefinition).toList();
            AgentMessage sysMsg = AgentMessage.of(Message.SystemMessage.of(systemPrompt, defs));
            if (!messages.isEmpty()
                    && messages.get(0) instanceof AgentMessage.LlmMessage llm
                    && llm.message() instanceof Message.SystemMessage) {
                messages.set(0, sysMsg);
            } else {
                messages.add(0, sysMsg);
            }
        }
    }

    public void setModel(Model model) {
        this.model = model;
    }

    public Model model() {
        return model;
    }

    public void setThinkingLevel(ThinkingLevel thinkingLevel) {
        this.thinkingLevel = thinkingLevel;
    }

    public ThinkingLevel thinkingLevel() {
        return thinkingLevel;
    }

    public void setTools(List<AgentTool> tools) {
        this.tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public List<AgentTool> tools() {
        return tools;
    }

    public void setToolExecutionMode(ToolExecutionMode mode) {
        this.toolExecutionMode = mode;
    }

    public void setSteeringMode(QueueMode mode) {
        this.steeringMode = mode;
    }

    public void setFollowUpMode(QueueMode mode) {
        this.followUpMode = mode;
    }

    public void setApiKeyResolver(Function<String, String> apiKeyResolver) {
        this.apiKeyResolver = apiKeyResolver;
    }

    public void setConvertToLlm(Function<List<AgentMessage>, List<Message>> convertToLlm) {
        this.convertToLlm = convertToLlm;
    }

    public void setTransformContext(Function<List<AgentMessage>, List<AgentMessage>> transformContext) {
        this.transformContext = transformContext;
    }

    public void setBeforeToolCall(AgentHooks.BeforeToolCall beforeToolCall) {
        this.beforeToolCall = beforeToolCall;
    }

    public void setAfterToolCall(AgentHooks.AfterToolCall afterToolCall) {
        this.afterToolCall = afterToolCall;
    }

    public void setPrepareNextTurn(AgentHooks.PrepareNextTurn prepareNextTurn) {
        this.prepareNextTurn = prepareNextTurn;
    }

    public void setFinishTurn(AgentHooks.FinishTurn finishTurn) {
        this.finishTurn = finishTurn;
    }

    public List<AgentMessage> messages() {
        synchronized (messages) {
            return List.copyOf(messages);
        }
    }

    public void replaceMessages(List<AgentMessage> newMessages) {
        synchronized (messages) {
            messages.clear();
            if (newMessages != null) {
                messages.addAll(newMessages);
            }
        }
    }

    public boolean isStreaming() {
        return isStreaming;
    }

    public AgentMessage streamingMessage() {
        return streamingMessage;
    }

    public Set<String> pendingToolCalls() {
        synchronized (pendingToolCalls) {
            return Set.copyOf(pendingToolCalls);
        }
    }

    public String errorMessage() {
        return errorMessage;
    }

    public synchronized void steer(AgentMessage message) {
        steeringQueue.addLast(message);
    }

    public synchronized void followUp(AgentMessage message) {
        followUpQueue.addLast(message);
    }

    public synchronized void clearAllQueues() {
        steeringQueue.clear();
        followUpQueue.clear();
    }

    public synchronized int steeringCount() {
        return steeringQueue.size();
    }

    public synchronized int followUpCount() {
        return followUpQueue.size();
    }

    public void abort() {
        CancellationToken signal = this.activeSignal;
        if (signal != null) {
            signal.cancel();
        }
    }

    public void waitForIdle() {
        CompletableFuture<Void> future = this.runningFuture;
        if (future != null) {
            future.join();
        }
    }

    public void reset() {
        abort();
        synchronized (messages) {
            messages.clear();
        }
        clearAllQueues();
        streamingMessage = null;
        pendingToolCalls.clear();
        errorMessage = null;
    }

    public CompletableFuture<List<AgentMessage>> prompt(String text) {
        return prompt(List.of(AgentMessage.of(Message.UserMessage.text(text))));
    }

    public synchronized CompletableFuture<List<AgentMessage>> prompt(List<AgentMessage> promptMessages) {
        if (isStreaming) {
            throw new IllegalStateException("Agent is already processing a prompt. Use steer() or followUp().");
        }
        isStreaming = true;
        errorMessage = null;
        CancellationToken signal = new CancellationToken();
        this.activeSignal = signal;

        AgentContext context = new AgentContext(messages(), tools);
        AgentLoopConfig config = buildLoopConfig();

        CompletableFuture<List<AgentMessage>> resultFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return AgentLoop.runAgentLoop(promptMessages, context, config, this::processEvent, signal, streamFn);
            } finally {
                isStreaming = false;
                streamingMessage = null;
                pendingToolCalls.clear();
                activeSignal = null;
            }
        });
        this.runningFuture = resultFuture.thenApply(ignored -> null);
        return resultFuture;
    }

    public synchronized CompletableFuture<List<AgentMessage>> continueRun() {
        if (isStreaming) {
            throw new IllegalStateException("Agent is already processing. Wait for completion before continueRun().");
        }
        isStreaming = true;
        errorMessage = null;
        CancellationToken signal = new CancellationToken();
        this.activeSignal = signal;

        AgentContext context = new AgentContext(messages(), tools);
        AgentLoopConfig config = buildLoopConfig();

        CompletableFuture<List<AgentMessage>> resultFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return AgentLoop.runAgentLoopContinue(context, config, this::processEvent, signal, streamFn);
            } finally {
                isStreaming = false;
                streamingMessage = null;
                pendingToolCalls.clear();
                activeSignal = null;
            }
        });
        this.runningFuture = resultFuture.thenApply(ignored -> null);
        return resultFuture;
    }

    private AgentLoopConfig buildLoopConfig() {
        return AgentLoopConfig.builder(model)
                .reasoning(thinkingLevel)
                .apiKeyResolver(apiKeyResolver)
                .convertToLlm(convertToLlm)
                .transformContext(transformContext)
                .toolExecutionMode(toolExecutionMode)
                .getSteeringMessages(() -> drainQueue(steeringQueue, steeringMode))
                .getFollowUpMessages(() -> drainQueue(followUpQueue, followUpMode))
                .beforeToolCall(beforeToolCall)
                .afterToolCall(afterToolCall)
                .prepareNextTurn(prepareNextTurn)
                .finishTurn(finishTurn)
                .build();
    }

    private synchronized List<AgentMessage> drainQueue(Deque<AgentMessage> queue, QueueMode mode) {
        if (queue.isEmpty()) {
            return List.of();
        }
        if (mode == QueueMode.ONE_AT_A_TIME) {
            return List.of(queue.removeFirst());
        }
        List<AgentMessage> all = new ArrayList<>(queue);
        queue.clear();
        return all;
    }

    private void processEvent(AgentEvent event) {
        if (event instanceof AgentEvent.MessageStart ms) {
            if (ms.message() instanceof AgentMessage.LlmMessage llm
                    && llm.message() instanceof Message.AssistantMessage) {
                streamingMessage = ms.message();
            }
        } else if (event instanceof AgentEvent.MessageUpdate mu) {
            streamingMessage = mu.message();
        } else if (event instanceof AgentEvent.MessageEnd me) {
            streamingMessage = null;
            messages.add(me.message());
            if (me.message() instanceof AgentMessage.LlmMessage llm
                    && llm.message() instanceof Message.AssistantMessage asst
                    && asst.errorMessage() != null) {
                errorMessage = asst.errorMessage();
            }
        } else if (event instanceof AgentEvent.ToolExecutionStart tes) {
            pendingToolCalls.add(tes.toolCallId());
        } else if (event instanceof AgentEvent.ToolExecutionEnd tee) {
            pendingToolCalls.remove(tee.toolCallId());
        } else if (event instanceof AgentEvent.AgentEnd) {
            streamingMessage = null;
            pendingToolCalls.clear();
        }

        for (Consumer<AgentEvent> listener : listeners) {
            listener.accept(event);
        }
    }
}
