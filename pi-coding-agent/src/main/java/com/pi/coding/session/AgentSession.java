package com.pi.coding.session;

import com.pi.agent.Agent;
import com.pi.agent.loop.AgentHooks;
import com.pi.agent.model.AgentContext;
import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.ThinkingLevel;
import com.pi.ai.provider.OpenAiCompletionsClient;
import com.pi.ai.stream.StreamFunction;
import com.pi.ai.util.ContextOverflow;
import com.pi.coding.core.Extension;
import com.pi.coding.core.SkillLoader;
import com.pi.coding.core.SystemPromptBuilder;
import com.pi.coding.memory.MarkdownMemoryStore;
import com.pi.coding.memory.MemoryStore;
import com.pi.coding.tools.CodingTools;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Central orchestrator wiring Agent + SessionManager + CodingTools + MemoryStore + Extensions + Compaction + Auto-Recovery.
 * All upper modes (Interactive CLI, Print/JSON, RPC) are thin adapters over AgentSession.
 */
public final class AgentSession {

    private final Path cwd;
    private final Agent agent;
    private SessionManager sessionManager;
    private final StreamFunction streamFn;
    private final List<Extension> extensions;
    private final List<SkillLoader.Skill> skills;
    private final String customAppendPrompt;
    private final MemoryStore memoryStore;
    private volatile String apiKey;
    private volatile RecoveryConfig recoveryConfig;
    private volatile boolean overflowRecoveryAttempted = false;
    private final LoopGuard loopGuard = new LoopGuard();

    private final List<Consumer<AgentSessionEvent>> listeners = new CopyOnWriteArrayList<>();

    public AgentSession(
            Path cwd,
            Model model,
            StreamFunction streamFn,
            String apiKey,
            SessionManager sessionManager,
            List<Extension> extensions,
            List<SkillLoader.Skill> skills,
            String customAppendPrompt
    ) {
        this(cwd, model, streamFn, apiKey, sessionManager, extensions, skills, customAppendPrompt, RecoveryConfig.defaults(), null);
    }

    public AgentSession(
            Path cwd,
            Model model,
            StreamFunction streamFn,
            String apiKey,
            SessionManager sessionManager,
            List<Extension> extensions,
            List<SkillLoader.Skill> skills,
            String customAppendPrompt,
            RecoveryConfig recoveryConfig
    ) {
        this(cwd, model, streamFn, apiKey, sessionManager, extensions, skills, customAppendPrompt, recoveryConfig, null);
    }

    public AgentSession(
            Path cwd,
            Model model,
            StreamFunction streamFn,
            String apiKey,
            SessionManager sessionManager,
            List<Extension> extensions,
            List<SkillLoader.Skill> skills,
            String customAppendPrompt,
            RecoveryConfig recoveryConfig,
            MemoryStore memoryStore
    ) {
        this.cwd = cwd.toAbsolutePath().normalize();
        this.streamFn = streamFn;
        this.apiKey = apiKey;
        this.sessionManager = sessionManager;
        this.extensions = extensions == null ? List.of() : List.copyOf(extensions);
        this.skills = skills == null ? List.of() : List.copyOf(skills);
        this.customAppendPrompt = customAppendPrompt;
        this.recoveryConfig = recoveryConfig == null ? RecoveryConfig.defaults() : recoveryConfig;
        this.memoryStore = memoryStore == null ? new MarkdownMemoryStore(this.cwd, null) : memoryStore;

        if (this.streamFn instanceof OpenAiCompletionsClient client) {
            client.onRetry(ev -> emit(new AgentSessionEvent.AutoRetryStart(
                    ev.attempt(), ev.maxAttempts(), ev.delayMs(), ev.statusCode(), ev.errorMessage()
            )));
        }

        this.agent = new Agent(model, streamFn);
        this.agent.setApiKeyResolver(provider -> this.apiKey);

        List<AgentTool> allTools = new ArrayList<>(CodingTools.createCodingTools(this.cwd, this.memoryStore));
        StringBuilder extPrompt = new StringBuilder();
        if (this.customAppendPrompt != null && !this.customAppendPrompt.isBlank()) {
            extPrompt.append(this.customAppendPrompt);
        }
        for (Extension ext : this.extensions) {
            allTools.addAll(ext.additionalTools());
            String append = ext.appendSystemPrompt();
            if (append != null && !append.isBlank()) {
                if (!extPrompt.isEmpty()) extPrompt.append("\n\n");
                extPrompt.append(append);
            }
        }
        this.agent.setTools(allTools);

        String systemPrompt = SystemPromptBuilder.build(this.cwd, allTools, this.skills, extPrompt.toString(), this.memoryStore);
        this.agent.setSystemPrompt(systemPrompt);

        wireSessionHooks();
        restoreFromSessionManager();
        this.agent.subscribe(this::onAgentEvent);
    }

    public MemoryStore memoryStore() {
        return memoryStore;
    }

    public RecoveryConfig recoveryConfig() {
        return recoveryConfig;
    }

    public void setRecoveryConfig(RecoveryConfig recoveryConfig) {
        this.recoveryConfig = recoveryConfig == null ? RecoveryConfig.defaults() : recoveryConfig;
    }

    private void wireSessionHooks() {
        agent.setPrepareNextTurn(lastTurn -> {
            long reportedInput = (lastTurn != null && lastTurn.message() != null && lastTurn.message().usage() != null)
                    ? lastTurn.message().usage().input()
                    : 0L;
            if (maybeCompactForThreshold(reportedInput)) {
                return new AgentHooks.LoopTurnUpdate(
                        new AgentContext(agent.messages(), lastTurn.context().tools()),
                        null,
                        null,
                        null
                );
            }
            return null;
        });

        agent.setBeforeToolCall(ctx -> {
            AgentHooks.BeforeToolCallResult guardResult = loopGuard.checkToolCall(
                    ctx.toolCall().name(), ctx.args(), this.recoveryConfig, this::emit
            );
            if (guardResult != null && guardResult.block()) {
                return guardResult;
            }
            for (Extension ext : extensions) {
                AgentHooks.BeforeToolCallResult res = ext.onBeforeToolCall(ctx);
                if (res != null && res.block()) {
                    return res;
                }
            }
            return AgentHooks.BeforeToolCallResult.allow();
        });

        agent.setFinishTurn(ctx -> loopGuard.checkFinishTurn(ctx, this.recoveryConfig, this::emit));

        if (!extensions.isEmpty()) {
            agent.setAfterToolCall(ctx -> {
                AgentToolResult current = ctx.result();
                for (Extension ext : extensions) {
                    AgentHooks.AfterToolCallContext nextCtx = new AgentHooks.AfterToolCallContext(
                            ctx.assistantMessage(), ctx.toolCall(), ctx.args(), current, ctx.context()
                    );
                    AgentToolResult updated = ext.onAfterToolCall(nextCtx);
                    if (updated != null) {
                        current = updated;
                    }
                }
                return current;
            });
        }
    }

    private void restoreFromSessionManager() {
        SessionManager.SessionContext ctx = sessionManager.buildSessionContext();
        if (!ctx.messages().isEmpty()) {
            List<AgentMessage> restored = new ArrayList<>();
            // Keep leading SystemMessage rebuilt for current tools/cwd
            if (!agent.messages().isEmpty()) {
                restored.add(agent.messages().get(0));
            }
            restored.addAll(ctx.messages());
            agent.replaceMessages(restored);
        }
        if (ctx.thinkingLevel() != null) {
            try {
                agent.setThinkingLevel(ThinkingLevel.valueOf(ctx.thinkingLevel().toUpperCase()));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    public Runnable subscribe(Consumer<AgentSessionEvent> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    public CompletableFuture<List<AgentMessage>> prompt(String text) {
        overflowRecoveryAttempted = false;
        loopGuard.reset();
        maybeCompactForThreshold(0L);
        return agent.prompt(text)
                .thenCompose(this::maybeRecoverFromOverflow)
                .whenComplete((msgs, err) -> emit(new AgentSessionEvent.AgentSettled()));
    }

    private CompletableFuture<List<AgentMessage>> maybeRecoverFromOverflow(List<AgentMessage> initialMsgs) {
        RecoveryConfig cfg = this.recoveryConfig;
        if (!cfg.autoCompactionEnabled() || overflowRecoveryAttempted) {
            return CompletableFuture.completedFuture(initialMsgs);
        }
        Message.AssistantMessage lastAssistant = findLastAssistant(initialMsgs);
        if (lastAssistant == null || !ContextOverflow.isOverflow(lastAssistant, agent.model().contextWindow())) {
            return CompletableFuture.completedFuture(initialMsgs);
        }
        overflowRecoveryAttempted = true;
        String failedEntryId = rollbackTrailingAssistantError();
        Compaction.CompactionResult res = compactInternal(cfg.keepRecentMessages(), "overflow", true);
        if (!res.compacted()) {
            if (failedEntryId != null) {
                sessionManager.branch(failedEntryId);
                restoreFromSessionManager();
            }
            return CompletableFuture.completedFuture(initialMsgs);
        }
        return agent.continueRun().thenApply(retryMsgs -> {
            List<AgentMessage> combined = new ArrayList<>(initialMsgs);
            combined.addAll(retryMsgs);
            return List.copyOf(combined);
        });
    }

    private synchronized String rollbackTrailingAssistantError() {
        String leaf = sessionManager.leafId();
        SessionEntry entry = sessionManager.getEntry(leaf);
        if (entry instanceof SessionEntry.MessageEntry me
                && me.message() instanceof Message.AssistantMessage am
                && am.stopReason() == StopReason.ERROR) {
            sessionManager.branch(me.parentId());
            return leaf;
        }
        return null;
    }

    private synchronized boolean maybeCompactForThreshold(long reportedInputTokens) {
        RecoveryConfig cfg = this.recoveryConfig;
        int window = agent.model().contextWindow();
        if (!cfg.autoCompactionEnabled() || window <= 0) {
            return false;
        }
        long currentTokens = reportedInputTokens > 0L
                ? reportedInputTokens
                : Compaction.estimateAgentMessageTokens(agent.messages());
        long threshold = Math.round(window * cfg.compactionThresholdRatio());
        if (currentTokens < threshold) {
            return false;
        }
        Compaction.CompactionResult res = compactInternal(cfg.keepRecentMessages(), "threshold", false);
        return res.compacted();
    }

    private static Message.AssistantMessage findLastAssistant(List<AgentMessage> messages) {
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof AgentMessage.LlmMessage llm
                    && llm.message() instanceof Message.AssistantMessage am) {
                return am;
            }
        }
        return null;
    }

    public void steer(String text) {
        agent.steer(AgentMessage.of(Message.UserMessage.text(text)));
    }

    public void followUp(String text) {
        agent.followUp(AgentMessage.of(Message.UserMessage.text(text)));
    }

    public void abort() {
        agent.abort();
    }

    public void waitForIdle() {
        agent.waitForIdle();
    }

    public synchronized Compaction.CompactionResult compact(int keepRecentMessages) {
        return compactInternal(keepRecentMessages, "manual", false);
    }

    private synchronized Compaction.CompactionResult compactInternal(
            int keepRecentMessages,
            String reason,
            boolean willRetryIfCompacted
    ) {
        emit(new AgentSessionEvent.CompactionStart(reason));
        Compaction.CompactionResult result = Compaction.compact(
                sessionManager, agent.model(), streamFn, apiKey, keepRecentMessages
        );
        if (result.compacted()) {
            restoreFromSessionManager();
        }
        boolean willRetry = willRetryIfCompacted && result.compacted();
        emit(new AgentSessionEvent.CompactionEnd(
                reason, result.compacted(), result.tokensBefore(), result.summary(), willRetry
        ));
        return result;
    }

    public synchronized void branch(String entryId) {
        sessionManager.branch(entryId);
        // Reset agent messages back to leading system prompt + chosen branch
        List<AgentMessage> sys = agent.messages().isEmpty()
                ? List.of()
                : List.of(agent.messages().get(0));
        agent.replaceMessages(sys);
        restoreFromSessionManager();
    }

    public synchronized void newSession(SessionManager freshManager) {
        agent.reset();
        this.sessionManager = freshManager;
        String systemPrompt = SystemPromptBuilder.build(cwd, agent.tools(), skills, customAppendPrompt, memoryStore);
        agent.setSystemPrompt(systemPrompt);
    }

    public synchronized void switchSession(SessionManager targetManager) {
        agent.reset();
        this.sessionManager = targetManager;
        String systemPrompt = SystemPromptBuilder.build(cwd, agent.tools(), skills, customAppendPrompt, memoryStore);
        agent.setSystemPrompt(systemPrompt);
        restoreFromSessionManager();
    }

    public Model model() {
        return agent.model();
    }

    public long estimatedTokens() {
        return Compaction.estimateAgentMessageTokens(agent.messages());
    }

    public void setModel(Model model) {
        agent.setModel(model);
        sessionManager.appendModelChange(model.provider(), model.id());
    }

    public void setThinkingLevel(ThinkingLevel level) {
        agent.setThinkingLevel(level);
        sessionManager.appendThinkingLevelChange(level.wireValue());
    }

    public Map<String, Object> stateSnapshot() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("sessionId", sessionManager.sessionId());
        state.put("sessionFile", sessionManager.sessionFile() == null ? null : sessionManager.sessionFile().toString());
        state.put("leafId", sessionManager.leafId());
        state.put("cwd", cwd.toString());
        state.put("model", agent.model().id());
        state.put("provider", agent.model().provider());
        state.put("contextWindow", agent.model().contextWindow());
        state.put("estimatedTokens", estimatedTokens());
        state.put("thinkingLevel", agent.thinkingLevel().wireValue());
        state.put("isStreaming", agent.isStreaming());
        state.put("messageCount", agent.messages().size());
        state.put("memoryCount", memoryStore.listAll().size());
        state.put("sharedMemoryDir", memoryStore.sharedDir() == null ? null : memoryStore.sharedDir().toString());
        return state;
    }

    public List<AgentMessage> messages() {
        return agent.messages();
    }

    public SessionManager sessionManager() {
        return sessionManager;
    }

    public boolean isStreaming() {
        return agent.isStreaming();
    }

    private void onAgentEvent(AgentEvent event) {
        if (event instanceof AgentEvent.MessageEnd me) {
            if (me.message() instanceof AgentMessage.LlmMessage llm
                    && !(llm.message() instanceof Message.SystemMessage)) {
                sessionManager.appendMessage(llm.message());
            }
        }
        emit(AgentSessionEvent.fromAgentEvent(event));
    }

    private void emit(AgentSessionEvent record) {
        for (Consumer<AgentSessionEvent> listener : listeners) {
            listener.accept(record);
        }
    }
}
