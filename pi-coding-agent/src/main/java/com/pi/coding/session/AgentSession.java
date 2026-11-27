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
import com.pi.ai.util.PiJson;
import com.pi.coding.core.Extension;
import com.pi.coding.core.PiConfig;
import com.pi.coding.core.SkillLoader;
import com.pi.coding.core.SystemPromptBuilder;
import com.pi.coding.memory.MarkdownMemoryStore;
import com.pi.coding.memory.MemoryStore;
import com.pi.coding.tools.AskUserTool;
import com.pi.coding.tools.CodingTools;
import com.pi.coding.tools.TodoWriteTool;
import com.pi.coding.tools.WebSearchTool;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Central orchestrator wiring Agent + SessionManager + CodingTools + MemoryStore + Extensions + Compaction + Auto-Recovery.
 * All upper modes (Interactive CLI, Print/JSON, RPC, Web) are thin adapters over AgentSession.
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
    private final TodoWriteTool.TodoStore todoStore = new TodoWriteTool.TodoStore();
    private final AskUserTool askUserTool = new AskUserTool();
    private volatile String apiKey;
    private volatile WebSearchTool.SearchConfig searchConfig;
    private volatile PiConfig configStore;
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
        this.searchConfig = WebSearchTool.SearchConfig.fromEnvironment();

        if (this.streamFn instanceof OpenAiCompletionsClient client) {
            client.onRetry(ev -> emit(new AgentSessionEvent.AutoRetryStart(
                    ev.attempt(), ev.maxAttempts(), ev.delayMs(), ev.statusCode(), ev.errorMessage()
            )));
        }

        this.agent = new Agent(model, streamFn);
        this.agent.setApiKeyResolver(provider -> this.apiKey);

        rebuildToolsAndSystemPrompt();
        wireSessionHooks();
        restoreFromSessionManager();
        this.agent.subscribe(this::onAgentEvent);
    }

    private synchronized void rebuildToolsAndSystemPrompt() {
        List<AgentTool> allTools = new ArrayList<>(CodingTools.createCodingTools(
                this.cwd, this.memoryStore, this.todoStore, this.askUserTool, this.searchConfig
        ));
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
    }

    public MemoryStore memoryStore() {
        return memoryStore;
    }

    public TodoWriteTool.TodoStore todoStore() {
        return todoStore;
    }

    public void setUserQuestionHandler(AskUserTool.UserQuestionHandler handler) {
        this.askUserTool.setHandler(handler);
    }

    public void setConfigStore(PiConfig configStore) {
        this.configStore = configStore;
    }

    public void setSearchConfig(WebSearchTool.SearchConfig searchConfig) {
        this.searchConfig = searchConfig;
        rebuildToolsAndSystemPrompt();
    }

    public boolean hasWebSearch() {
        return searchConfig != null;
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
        todoStore.clear();
        this.sessionManager = freshManager;
        String systemPrompt = SystemPromptBuilder.build(cwd, agent.tools(), skills, customAppendPrompt, memoryStore);
        agent.setSystemPrompt(systemPrompt);
    }

    public synchronized void switchSession(SessionManager targetManager) {
        agent.reset();
        todoStore.clear();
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

    /**
     * Hot-switches the active model id (keeping current provider/baseUrl/maxTokens) and records a ModelChangeEntry.
     */
    public synchronized Model switchModel(String modelId) {
        return switchModel(null, modelId, null, null);
    }

    public synchronized Model switchModel(String provider, String modelId, String baseUrl, String newApiKey) {
        return updateConnectionSettings(provider, modelId, baseUrl, newApiKey, null);
    }

    /**
     * Hot-updates model/provider/baseUrl/apiKey/tavilyApiKey and persists to local PiConfig (~/.pi/config.json) when wired.
     */
    public synchronized Model updateConnectionSettings(
            String provider,
            String modelId,
            String baseUrl,
            String newApiKey,
            String tavilyApiKey
    ) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("Model id must not be blank");
        }
        Model cur = agent.model();
        String nextProvider = (provider == null || provider.isBlank()) ? cur.provider() : provider.trim();
        String nextBaseUrl = (baseUrl == null || baseUrl.isBlank()) ? cur.baseUrl() : baseUrl.trim();
        if (newApiKey != null && !newApiKey.isBlank()) {
            this.apiKey = newApiKey.trim();
        }
        if (tavilyApiKey != null && !tavilyApiKey.isBlank()) {
            this.searchConfig = new WebSearchTool.SearchConfig(
                    WebSearchTool.Backend.TAVILY, tavilyApiKey.trim(), "https://api.tavily.com/search"
            );
            rebuildToolsAndSystemPrompt();
        }
        Model next = new Model(
                modelId.trim(),
                modelId.trim(),
                cur.api(),
                nextProvider,
                nextBaseUrl,
                cur.reasoning(),
                cur.contextWindow(),
                cur.maxTokens()
        );
        setModel(next);
        if (configStore != null) {
            PiConfig.Data merged = configStore.load().mergedWith(
                    nextProvider,
                    nextBaseUrl,
                    this.apiKey,
                    next.id(),
                    tavilyApiKey
            );
            configStore.save(merged);
        }
        return next;
    }

    /**
     * Queries OpenAI-compatible GET <baseUrl>/models (3s timeout) and merges with PI_MODELS + current model.
     */
    public List<String> listAvailableModels() {
        Set<String> models = new LinkedHashSet<>();
        Model cur = agent.model();
        if (cur != null && cur.id() != null && !cur.id().isBlank()) {
            models.add(cur.id());
        }
        String presetEnv = System.getenv("PI_MODELS");
        if (presetEnv != null && !presetEnv.isBlank()) {
            for (String item : presetEnv.split(",")) {
                if (!item.isBlank()) {
                    models.add(item.trim());
                }
            }
        }
        if (cur != null && cur.baseUrl() != null && cur.baseUrl().startsWith("http")) {
            try {
                String base = cur.baseUrl().replaceAll("/+$", "");
                if (base.endsWith("/chat/completions")) {
                    base = base.substring(0, base.length() - "/chat/completions".length());
                }
                HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(base + "/models"))
                        .timeout(Duration.ofSeconds(3))
                        .GET();
                if (apiKey != null && !apiKey.isBlank()) {
                    req.header("Authorization", "Bearer " + apiKey);
                }
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
                HttpResponse<String> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    Map<String, Object> parsed = PiJson.parseObject(resp.body());
                    if (parsed.get("data") instanceof List<?> data) {
                        for (Object entry : data) {
                            if (entry instanceof Map<?, ?> m && m.get("id") instanceof String id && !id.isBlank()) {
                                models.add(id.trim());
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return List.copyOf(models);
    }

    public void setThinkingLevel(ThinkingLevel level) {
        agent.setThinkingLevel(level);
        sessionManager.appendThinkingLevelChange(level.wireValue());
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    public Map<String, Object> stateSnapshot() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("sessionId", sessionManager.sessionId());
        state.put("sessionFile", sessionManager.sessionFile() == null ? null : sessionManager.sessionFile().toString());
        state.put("leafId", sessionManager.leafId());
        state.put("cwd", cwd.toString());
        state.put("model", agent.model().id());
        state.put("provider", agent.model().provider());
        state.put("baseUrl", agent.model().baseUrl());
        state.put("hasApiKey", hasApiKey());
        state.put("webSearchEnabled", hasWebSearch());
        state.put("searchBackend", searchConfig == null ? null : searchConfig.backend().name().toLowerCase());
        state.put("configFile", configStore == null ? null : configStore.filePath().toString());
        state.put("contextWindow", agent.model().contextWindow());
        state.put("estimatedTokens", estimatedTokens());
        state.put("thinkingLevel", agent.thinkingLevel().wireValue());
        state.put("isStreaming", agent.isStreaming());
        state.put("messageCount", agent.messages().size());
        state.put("memoryCount", memoryStore.listAll().size());
        state.put("sharedMemoryDir", memoryStore.sharedDir() == null ? null : memoryStore.sharedDir().toString());
        state.put("todos", todoStore.items().stream().map(TodoWriteTool.TodoItem::toMap).toList());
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
