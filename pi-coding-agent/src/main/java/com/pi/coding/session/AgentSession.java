package com.pi.coding.session;

import com.pi.agent.Agent;
import com.pi.agent.loop.AgentHooks;
import com.pi.agent.model.AgentEvent;
import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.coding.core.Extension;
import com.pi.coding.core.SkillLoader;
import com.pi.coding.core.SystemPromptBuilder;
import com.pi.coding.tools.CodingTools;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.ThinkingLevel;
import com.pi.ai.stream.StreamFunction;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Central orchestrator wiring Agent + SessionManager + CodingTools + Extensions + Compaction.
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
    private volatile String apiKey;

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
        this.cwd = cwd.toAbsolutePath().normalize();
        this.streamFn = streamFn;
        this.apiKey = apiKey;
        this.sessionManager = sessionManager;
        this.extensions = extensions == null ? List.of() : List.copyOf(extensions);
        this.skills = skills == null ? List.of() : List.copyOf(skills);
        this.customAppendPrompt = customAppendPrompt;

        this.agent = new Agent(model, streamFn);
        this.agent.setApiKeyResolver(provider -> this.apiKey);

        List<AgentTool> allTools = new ArrayList<>(CodingTools.createCodingTools(this.cwd));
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

        String systemPrompt = SystemPromptBuilder.build(this.cwd, allTools, this.skills, extPrompt.toString());
        this.agent.setSystemPrompt(systemPrompt);

        wireExtensionHooks();
        restoreFromSessionManager();
        this.agent.subscribe(this::onAgentEvent);
    }

    private void wireExtensionHooks() {
        if (extensions.isEmpty()) {
            return;
        }
        agent.setBeforeToolCall(ctx -> {
            for (Extension ext : extensions) {
                AgentHooks.BeforeToolCallResult res = ext.onBeforeToolCall(ctx);
                if (res != null && res.block()) {
                    return res;
                }
            }
            return AgentHooks.BeforeToolCallResult.allow();
        });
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
        return agent.prompt(text).whenComplete((msgs, err) -> emit(new AgentSessionEvent.AgentSettled()));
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
        emit(new AgentSessionEvent.CompactionStart());
        Compaction.CompactionResult result = Compaction.compact(
                sessionManager, agent.model(), streamFn, apiKey, keepRecentMessages
        );
        if (result.compacted()) {
            restoreFromSessionManager();
        }
        emit(new AgentSessionEvent.CompactionEnd(result.compacted(), result.tokensBefore(), result.summary()));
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
        String systemPrompt = SystemPromptBuilder.build(cwd, agent.tools(), skills, customAppendPrompt);
        agent.setSystemPrompt(systemPrompt);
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
        state.put("thinkingLevel", agent.thinkingLevel().wireValue());
        state.put("isStreaming", agent.isStreaming());
        state.put("messageCount", agent.messages().size());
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
