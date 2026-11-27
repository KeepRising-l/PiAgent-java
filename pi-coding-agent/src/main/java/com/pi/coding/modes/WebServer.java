package com.pi.coding.modes;

import com.pi.agent.loop.AgentHooks;
import com.pi.ai.model.Message;
import com.pi.ai.util.PiJson;
import com.pi.coding.core.Extension;
import com.pi.coding.memory.MemoryEntry;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.AgentSessionEvent;
import com.pi.coding.session.SessionEntry;
import com.pi.coding.session.SessionManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Lightweight JDK HttpServer bridge exposing AgentSession over REST + Server-Sent Events (SSE),
 * with native Human-in-the-Loop approval gating for high-risk tools (bash, write, edit, memory_delete).
 */
public final class WebServer {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "node_modules", "target", ".idea", "dist", "build", ".gradle"
    );

    /**
     * Extension hook that suspends high-risk tool executions until approved or rejected via the Web UI.
     */
    public static final class ApprovalGate implements Extension {

        private static final Set<String> HIGH_RISK_TOOLS = Set.of("bash", "write", "edit", "memory_delete");

        public record PendingApproval(
                String approvalId,
                String toolCallId,
                String toolName,
                Map<String, Object> args,
                long createdAt,
                CompletableFuture<Boolean> decision
        ) {
            public Map<String, Object> toWireMap() {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("approvalId", approvalId);
                m.put("toolCallId", toolCallId);
                m.put("toolName", toolName);
                m.put("args", args);
                m.put("createdAt", createdAt);
                return m;
            }
        }

        private volatile boolean enabled = true;
        private volatile Consumer<Map<String, Object>> eventBroadcaster;
        private final Map<String, PendingApproval> pending = new ConcurrentHashMap<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
            if (!enabled) {
                resolveAll(true);
            }
        }

        public void setEventBroadcaster(Consumer<Map<String, Object>> broadcaster) {
            this.eventBroadcaster = broadcaster;
        }

        public List<Map<String, Object>> pendingWireList() {
            return pending.values().stream()
                    .sorted(Comparator.comparingLong(PendingApproval::createdAt))
                    .map(PendingApproval::toWireMap)
                    .toList();
        }

        public boolean resolve(String approvalId, boolean approved) {
            PendingApproval item = pending.remove(approvalId);
            if (item == null) {
                return false;
            }
            item.decision().complete(approved);
            broadcast(Map.of(
                    "type", "approval_resolved",
                    "approvalId", approvalId,
                    "toolCallId", item.toolCallId(),
                    "toolName", item.toolName(),
                    "approved", approved
            ));
            return true;
        }

        public void resolveAll(boolean approved) {
            for (String id : List.copyOf(pending.keySet())) {
                resolve(id, approved);
            }
        }

        @Override
        public AgentHooks.BeforeToolCallResult onBeforeToolCall(AgentHooks.BeforeToolCallContext ctx) {
            String toolName = ctx.toolCall().name();
            if (!enabled || !HIGH_RISK_TOOLS.contains(toolName)) {
                return AgentHooks.BeforeToolCallResult.allow();
            }
            String approvalId = "apr_" + UUID.randomUUID().toString().substring(0, 8);
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            PendingApproval item = new PendingApproval(
                    approvalId,
                    ctx.toolCall().id(),
                    toolName,
                    ctx.args() == null ? Map.of() : ctx.args(),
                    System.currentTimeMillis(),
                    future
            );
            pending.put(approvalId, item);

            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("type", "approval_required");
            ev.putAll(item.toWireMap());
            broadcast(ev);

            try {
                boolean approved = future.get(30, TimeUnit.MINUTES);
                return approved
                        ? AgentHooks.BeforeToolCallResult.allow()
                        : AgentHooks.BeforeToolCallResult.block("User denied execution of " + toolName + ".");
            } catch (Exception e) {
                pending.remove(approvalId);
                return AgentHooks.BeforeToolCallResult.block("Approval cancelled or timed out for " + toolName + ".");
            }
        }

        private void broadcast(Map<String, Object> payload) {
            Consumer<Map<String, Object>> b = this.eventBroadcaster;
            if (b != null) {
                b.accept(payload);
            }
        }
    }

    public record PendingQuestion(
            String questionId,
            String toolCallId,
            String question,
            List<String> options,
            long createdAt,
            CompletableFuture<String> answer
    ) {
        public Map<String, Object> toWireMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("questionId", questionId);
            m.put("toolCallId", toolCallId);
            m.put("question", question);
            m.put("options", options);
            m.put("createdAt", createdAt);
            return m;
        }
    }

    private final AgentSession session;
    private final Path cwd;
    private final Path sessionDir;
    private final Path webDistDir;
    private final ApprovalGate approvalGate;
    private final int port;

    private final List<SseClient> sseClients = new CopyOnWriteArrayList<>();
    private final List<Map<String, Object>> toolDiffs = new CopyOnWriteArrayList<>();
    private final Map<String, PendingQuestion> pendingQuestions = new ConcurrentHashMap<>();
    private HttpServer server;
    private Runnable sessionUnsubscribe;

    public WebServer(
            AgentSession session,
            Path cwd,
            Path sessionDir,
            Path webDistDir,
            ApprovalGate approvalGate,
            int port
    ) {
        this.session = session;
        this.cwd = cwd.toAbsolutePath().normalize();
        this.sessionDir = sessionDir;
        this.webDistDir = webDistDir;
        this.approvalGate = approvalGate;
        this.port = port;
    }

    public int start() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "pi-web-http");
            t.setDaemon(true);
            return t;
        }));

        if (approvalGate != null) {
            approvalGate.setEventBroadcaster(this::broadcastEvent);
        }

        session.todoStore().onChange(items -> broadcastEvent(Map.of(
                "type", "todos_updated",
                "todos", items.stream().map(com.pi.coding.tools.TodoWriteTool.TodoItem::toMap).toList()
        )));

        session.setUserQuestionHandler((toolCallId, question, options, signal) -> {
            String qId = "q_" + UUID.randomUUID().toString().substring(0, 8);
            CompletableFuture<String> future = new CompletableFuture<>();
            PendingQuestion pq = new PendingQuestion(qId, toolCallId, question, options, System.currentTimeMillis(), future);
            pendingQuestions.put(qId, pq);
            Runnable unreg = signal == null ? null : signal.onCancel(() -> future.complete(""));

            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("type", "user_question_required");
            ev.putAll(pq.toWireMap());
            broadcastEvent(ev);

            try {
                return future.get(30, TimeUnit.MINUTES);
            } finally {
                pendingQuestions.remove(qId);
                if (unreg != null) {
                    unreg.run();
                }
            }
        });

        this.sessionUnsubscribe = session.subscribe(event -> {
            if (event instanceof AgentSessionEvent.ToolExecutionEnd te && !te.isError() && te.result() != null) {
                recordToolDiff(te);
            }
            broadcastEvent(event.toWireMap());
        });

        server.createContext("/api/events", this::handleEvents);
        server.createContext("/api/state", this::handleState);
        server.createContext("/api/prompt", this::handlePrompt);
        server.createContext("/api/abort", this::handleAbort);
        server.createContext("/api/compact", this::handleCompact);
        server.createContext("/api/config", this::handleConfig);
        server.createContext("/api/approvals/", this::handleApproval);
        server.createContext("/api/questions/", this::handleQuestion);
        server.createContext("/api/models", this::handleModels);
        server.createContext("/api/model", this::handleModelSwitch);
        server.createContext("/api/sessions", this::handleSessions);
        server.createContext("/api/files", this::handleFiles);
        server.createContext("/api/file", this::handleFileRead);
        server.createContext("/api/diff", this::handleDiff);
        server.createContext("/api/memories", this::handleMemories);
        server.createContext("/", this::handleStatic);

        server.start();
        return server.getAddress().getPort();
    }

    public void stop() {
        if (approvalGate != null) {
            approvalGate.resolveAll(false);
        }
        cancelAllQuestions();
        if (sessionUnsubscribe != null) {
            sessionUnsubscribe.run();
        }
        for (SseClient client : sseClients) {
            client.close();
        }
        sseClients.clear();
        if (server != null) {
            server.stop(0);
        }
    }

    private void cancelAllQuestions() {
        for (String id : List.copyOf(pendingQuestions.keySet())) {
            PendingQuestion pq = pendingQuestions.remove(id);
            if (pq != null) {
                pq.answer().complete("");
            }
        }
    }

    private void recordToolDiff(AgentSessionEvent.ToolExecutionEnd te) {
        if (!("edit".equals(te.toolName()) || "write".equals(te.toolName()))) {
            return;
        }
        Object detailsObj = te.result().details();
        if (!(detailsObj instanceof Map<?, ?> details)) {
            return;
        }
        String path = details.get("path") == null ? "" : String.valueOf(details.get("path"));
        String diff = details.get("diff") instanceof String d ? d : null;
        if (diff == null && "write".equals(te.toolName())) {
            diff = "@@ new/overwritten file (" + details.get("bytes") + " bytes) @@";
        }
        if (diff != null) {
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("toolCallId", te.toolCallId());
            rec.put("toolName", te.toolName());
            rec.put("path", relativize(path));
            rec.put("diff", diff);
            rec.put("timestamp", System.currentTimeMillis());
            toolDiffs.add(rec);
        }
    }

    private String relativize(String rawPath) {
        try {
            Path p = Path.of(rawPath).toAbsolutePath().normalize();
            if (p.startsWith(cwd)) {
                return cwd.relativize(p).toString().replace('\\', '/');
            }
        } catch (Exception ignored) {
        }
        return rawPath.replace('\\', '/');
    }

    private void handleEvents(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.sendResponseHeaders(200, 0);

        SseClient client = new SseClient(ex);
        sseClients.add(client);
        client.send(Map.of("type", "connected", "state", buildStatePayload()));
    }

    private void handleState(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        sendJson(ex, 200, buildStatePayload());
    }

    private Map<String, Object> buildStatePayload() {
        Map<String, Object> payload = new LinkedHashMap<>(session.stateSnapshot());
        payload.put("requireApproval", approvalGate != null && approvalGate.isEnabled());
        payload.put("messages", AgentSessionEvent.unwrapMessages(session.messages()));
        payload.put("pendingApprovals", approvalGate == null ? List.of() : approvalGate.pendingWireList());
        payload.put("pendingQuestions", pendingQuestions.values().stream()
                .sorted(Comparator.comparingLong(PendingQuestion::createdAt))
                .map(PendingQuestion::toWireMap)
                .toList());
        return payload;
    }

    private void handlePrompt(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        try {
            Map<String, Object> body = readJsonBody(ex);
            String message = body.get("message") instanceof String s ? s.trim() : "";
            String behavior = body.get("streamingBehavior") instanceof String s ? s : "";
            if (message.isEmpty()) {
                sendJson(ex, 400, Map.of("error", "Missing message"));
                return;
            }
            if (session.isStreaming()) {
                if ("steer".equals(behavior)) {
                    session.steer(message);
                    sendJson(ex, 200, Map.of("ok", true, "disposition", "queued"));
                    return;
                } else if ("followUp".equals(behavior)) {
                    session.followUp(message);
                    sendJson(ex, 200, Map.of("ok", true, "disposition", "queued"));
                    return;
                }
                sendJson(ex, 409, Map.of("error", "Agent is already processing"));
                return;
            }
            session.prompt(message);
            sendJson(ex, 200, Map.of("ok", true, "disposition", "started"));
        } catch (Exception e) {
            sendJson(ex, 400, Map.of("error", e.getMessage() == null ? "Bad request" : e.getMessage()));
        }
    }

    private void handleAbort(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        if (approvalGate != null) {
            approvalGate.resolveAll(false);
        }
        cancelAllQuestions();
        session.abort();
        sendJson(ex, 200, Map.of("ok", true));
    }

    private void handleCompact(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        var res = session.compact(4);
        sendJson(ex, 200, Map.of("compacted", res.compacted(), "tokensBefore", res.tokensBefore()));
    }

    private void handleConfig(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        Map<String, Object> body = readJsonBody(ex);
        if (approvalGate != null && body.get("requireApproval") instanceof Boolean b) {
            approvalGate.setEnabled(b);
        }
        sendJson(ex, 200, Map.of("ok", true, "requireApproval", approvalGate != null && approvalGate.isEnabled()));
    }

    private void handleApproval(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        String path = ex.getRequestURI().getPath();
        String id = path.substring("/api/approvals/".length());
        Map<String, Object> body = readJsonBody(ex);
        boolean approved = Boolean.TRUE.equals(body.get("approved"));
        boolean resolved = approvalGate != null && approvalGate.resolve(id, approved);
        sendJson(ex, resolved ? 200 : 404, Map.of("ok", resolved, "approvalId", id, "approved", approved));
    }

    private void handleQuestion(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        String path = ex.getRequestURI().getPath();
        String id = path.substring("/api/questions/".length());
        Map<String, Object> body = readJsonBody(ex);
        String answer = body.get("answer") == null ? "" : String.valueOf(body.get("answer"));
        PendingQuestion pq = pendingQuestions.remove(id);
        if (pq == null) {
            sendJson(ex, 404, Map.of("ok", false, "error", "Question not found"));
            return;
        }
        pq.answer().complete(answer);
        broadcastEvent(Map.of(
                "type", "user_question_resolved",
                "questionId", id,
                "toolCallId", pq.toolCallId(),
                "answer", answer
        ));
        sendJson(ex, 200, Map.of("ok", true, "questionId", id, "answer", answer));
    }

    private void handleModels(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        sendJson(ex, 200, Map.of(
                "current", session.model().id(),
                "provider", session.model().provider(),
                "baseUrl", session.model().baseUrl(),
                "models", session.listAvailableModels()
        ));
    }

    private void handleModelSwitch(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "POST")) return;
        try {
            Map<String, Object> body = readJsonBody(ex);
            String modelId = body.get("model") instanceof String s ? s.trim() : "";
            if (modelId.isEmpty()) {
                modelId = session.model().id();
            }
            String provider = body.get("provider") instanceof String s ? s : null;
            String baseUrl = body.get("baseUrl") instanceof String s ? s : null;
            String apiKey = body.get("apiKey") instanceof String s ? s : null;
            String tavilyApiKey = body.get("tavilyApiKey") instanceof String s ? s : null;
            var updated = session.updateConnectionSettings(provider, modelId, baseUrl, apiKey, tavilyApiKey);
            List<String> availableModels = session.listAvailableModels();
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("type", "model_changed");
            ev.put("model", updated.id());
            ev.put("provider", updated.provider());
            ev.put("baseUrl", updated.baseUrl());
            ev.put("hasApiKey", session.hasApiKey());
            ev.put("webSearchEnabled", session.hasWebSearch());
            broadcastEvent(ev);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ok", true);
            resp.put("model", updated.id());
            resp.put("provider", updated.provider());
            resp.put("baseUrl", updated.baseUrl());
            resp.put("hasApiKey", session.hasApiKey());
            resp.put("webSearchEnabled", session.hasWebSearch());
            resp.put("models", availableModels);
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendJson(ex, 400, Map.of("error", e.getMessage() == null ? "Invalid model" : e.getMessage()));
        }
    }

    private void handleSessions(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }
        String path = ex.getRequestURI().getPath();
        if ("POST".equalsIgnoreCase(ex.getRequestMethod()) && path.endsWith("/new")) {
            SessionManager fresh = sessionDir == null ? SessionManager.inMemory(cwd) : SessionManager.create(cwd, sessionDir);
            session.newSession(fresh);
            toolDiffs.clear();
            sendJson(ex, 200, buildStatePayload());
            return;
        }
        if ("POST".equalsIgnoreCase(ex.getRequestMethod()) && path.endsWith("/switch")) {
            Map<String, Object> body = readJsonBody(ex);
            String fileName = body.get("file") instanceof String s ? s : "";
            if (sessionDir == null || fileName.isBlank()) {
                sendJson(ex, 400, Map.of("error", "Session persistence directory is disabled or file missing"));
                return;
            }
            Path target = sessionDir.toAbsolutePath().normalize().resolve(fileName).normalize();
            if (!target.startsWith(sessionDir.toAbsolutePath().normalize()) || !Files.isRegularFile(target)) {
                sendJson(ex, 404, Map.of("error", "Session file not found"));
                return;
            }
            SessionManager opened = SessionManager.open(target, cwd);
            session.switchSession(opened);
            toolDiffs.clear();
            sendJson(ex, 200, buildStatePayload());
            return;
        }

        List<Map<String, Object>> list = new ArrayList<>();
        if (sessionDir != null && Files.isDirectory(sessionDir)) {
            try (var stream = Files.list(sessionDir)) {
                List<Path> files = stream
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jsonl"))
                        .sorted(Comparator.comparingLong(WebServer::lastModifiedSafe).reversed())
                        .limit(30)
                        .toList();
                for (Path p : files) {
                    list.add(summarizeSessionFile(p));
                }
            }
        }
        sendJson(ex, 200, Map.of("sessions", list, "activeSessionId", session.sessionManager().sessionId()));
    }

    private Map<String, Object> summarizeSessionFile(Path file) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("file", file.getFileName().toString());
        item.put("updatedAt", Instant.ofEpochMilli(lastModifiedSafe(file)).toString());
        String title = file.getFileName().toString();
        String sessionId = file.getFileName().toString();
        int messageCount = 0;
        try {
            SessionManager mgr = SessionManager.open(file, cwd);
            sessionId = mgr.sessionId();
            for (SessionEntry entry : mgr.getBranch()) {
                if (entry instanceof SessionEntry.MessageEntry me) {
                    messageCount++;
                    if (me.message() instanceof Message.UserMessage um && title.equals(file.getFileName().toString())) {
                        String txt = um.textContent().replaceAll("\\s+", " ").trim();
                        if (!txt.isEmpty()) {
                            title = txt.length() > 48 ? txt.substring(0, 48) + "..." : txt;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        item.put("id", sessionId);
        item.put("title", title);
        item.put("messageCount", messageCount);
        return item;
    }

    private void handleFiles(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        List<Map<String, Object>> tree = scanTree(cwd, 0, 4);
        sendJson(ex, 200, Map.of("cwd", cwd.toString(), "tree", tree));
    }

    private List<Map<String, Object>> scanTree(Path dir, int depth, int maxDepth) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        if (depth > maxDepth || !Files.isDirectory(dir)) {
            return nodes;
        }
        try (var stream = Files.list(dir)) {
            List<Path> children = stream
                    .filter(p -> !IGNORED_DIRS.contains(p.getFileName().toString()))
                    .sorted(Comparator.comparing((Path p) -> !Files.isDirectory(p))
                            .thenComparing(p -> p.getFileName().toString().toLowerCase()))
                    .limit(120)
                    .toList();
            for (Path child : children) {
                Map<String, Object> node = new LinkedHashMap<>();
                String rel = cwd.relativize(child).toString().replace('\\', '/');
                boolean isDir = Files.isDirectory(child);
                node.put("name", child.getFileName().toString());
                node.put("path", rel);
                node.put("type", isDir ? "dir" : "file");
                if (isDir && depth < maxDepth) {
                    node.put("children", scanTree(child, depth + 1, maxDepth));
                }
                nodes.add(node);
            }
        } catch (Exception ignored) {
        }
        return nodes;
    }

    private void handleFileRead(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        String relPath = queryParam(ex.getRequestURI().getRawQuery(), "path");
        if (relPath == null || relPath.isBlank()) {
            sendJson(ex, 400, Map.of("error", "Missing path parameter"));
            return;
        }
        Path target = cwd.resolve(relPath).normalize();
        if (!target.startsWith(cwd) || !Files.isRegularFile(target)) {
            sendJson(ex, 404, Map.of("error", "File not found"));
            return;
        }
        long size = Files.size(target);
        if (size > 200 * 1024) {
            sendJson(ex, 200, Map.of("path", relPath, "content", "[File too large to preview: " + size + " bytes]"));
            return;
        }
        String content = Files.readString(target, StandardCharsets.UTF_8);
        sendJson(ex, 200, Map.of("path", relPath, "content", content));
    }

    private void handleDiff(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        String gitDiff = runGitDiff();
        sendJson(ex, 200, Map.of("gitDiff", gitDiff, "toolDiffs", List.copyOf(toolDiffs)));
    }

    private String runGitDiff() {
        try {
            Process p = new ProcessBuilder("git", "-C", cwd.toString(), "-c", "core.safecrlf=false", "diff", "--no-color")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor(3, TimeUnit.SECONDS);
            return p.exitValue() == 0 ? out : "";
        } catch (Exception e) {
            return "";
        }
    }

    private void handleMemories(HttpExchange ex) throws IOException {
        if (handleCorsOrMethod(ex, "GET")) return;
        List<Map<String, Object>> items = new ArrayList<>();
        for (MemoryEntry e : session.memoryStore().listAll()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("scope", e.scope().wireValue());
            m.put("type", e.type());
            m.put("title", e.title());
            m.put("tags", e.tags());
            m.put("updatedAt", e.updatedAt());
            m.put("content", e.content());
            items.add(m);
        }
        sendJson(ex, 200, Map.of(
                "projectDir", session.memoryStore().projectDir().toString(),
                "sharedDir", session.memoryStore().sharedDir() == null ? "" : session.memoryStore().sharedDir().toString(),
                "memories", items
        ));
    }

    private void handleStatic(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if (webDistDir == null || !Files.isDirectory(webDistDir)) {
            byte[] msg = "pi-java Web API is running. Start the Vite dev server in web/ or build web/dist.".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            ex.sendResponseHeaders(200, msg.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(msg);
            }
            return;
        }
        String reqPath = ex.getRequestURI().getPath();
        if (reqPath == null || "/".equals(reqPath)) {
            reqPath = "/index.html";
        }
        Path target = webDistDir.resolve(reqPath.substring(1)).normalize();
        if (!target.startsWith(webDistDir) || !Files.isRegularFile(target)) {
            target = webDistDir.resolve("index.html");
        }
        if (!Files.isRegularFile(target)) {
            ex.sendResponseHeaders(404, -1);
            ex.close();
            return;
        }
        byte[] bytes = Files.readAllBytes(target);
        ex.getResponseHeaders().set("Content-Type", guessContentType(target.getFileName().toString()));
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void broadcastEvent(Map<String, Object> payload) {
        for (SseClient client : sseClients) {
            if (!client.send(payload)) {
                sseClients.remove(client);
            }
        }
    }

    private boolean handleCorsOrMethod(HttpExchange ex, String expectedMethod) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        if (!expectedMethod.equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Method not allowed"));
            return true;
        }
        return false;
    }

    private static void addCorsHeaders(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private static Map<String, Object> readJsonBody(HttpExchange ex) throws IOException {
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (raw.isBlank()) {
            return Map.of();
        }
        return PiJson.parseObject(raw);
    }

    private static void sendJson(HttpExchange ex, int status, Object data) throws IOException {
        byte[] bytes = PiJson.stringify(data).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static long lastModifiedSafe(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String guessContentType(String name) {
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".json")) return "application/json; charset=utf-8";
        if (name.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private static final class SseClient {
        private final HttpExchange exchange;
        private final OutputStream out;

        SseClient(HttpExchange exchange) {
            this.exchange = exchange;
            this.out = exchange.getResponseBody();
        }

        synchronized boolean send(Map<String, Object> payload) {
            try {
                byte[] frame = ("data: " + PiJson.stringify(payload) + "\n\n").getBytes(StandardCharsets.UTF_8);
                out.write(frame);
                out.flush();
                return true;
            } catch (Exception e) {
                close();
                return false;
            }
        }

        void close() {
            try {
                exchange.close();
            } catch (Exception ignored) {
            }
        }
    }
}
