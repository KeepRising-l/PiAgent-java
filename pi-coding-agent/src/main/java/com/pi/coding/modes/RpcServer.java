package com.pi.coding.modes;

import com.pi.ai.util.PiJson;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.AgentSessionEvent;
import com.pi.coding.session.SessionManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Strict LF-framed JSONL RPC server over stdin/stdout, mirroring Pi's docs/rpc.md:
 * - Reads UTF-8 bytes splitting strictly on LF ('\n'), stripping optional '\r'
 * - Writes one compact JSON object + '\n' per record to stdout
 * - Immediately acknowledges prompt with disposition="started"|"queued" while streaming events async
 */
public final class RpcServer {

    private final AgentSession session;
    private final Path cwd;
    private final Path sessionDir;
    private final InputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();

    public RpcServer(AgentSession session, Path cwd, Path sessionDir, InputStream in, OutputStream out) {
        this.session = session;
        this.cwd = cwd;
        this.sessionDir = sessionDir;
        this.in = in;
        this.out = out;
    }

    public void run() throws IOException {
        Runnable unsubscribe = session.subscribe(event -> writeRecord(event.toWireMap()));
        try {
            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) != -1) {
                for (int i = 0; i < read; i++) {
                    byte b = chunk[i];
                    if (b == '\n') {
                        String line = decodeLine(lineBuf.toByteArray());
                        lineBuf.reset();
                        if (!line.isEmpty()) {
                            handleLine(line);
                        }
                    } else {
                        lineBuf.write(b);
                    }
                }
            }
            // Handle trailing record without newline before EOF
            if (lineBuf.size() > 0) {
                String line = decodeLine(lineBuf.toByteArray());
                if (!line.isEmpty()) {
                    handleLine(line);
                }
            }
            // Orderly shutdown on stdin EOF: wait for active run to settle
            session.waitForIdle();
        } finally {
            unsubscribe.run();
        }
    }

    private void handleLine(String line) {
        Map<String, Object> cmd;
        try {
            cmd = PiJson.parseObject(line);
        } catch (Exception e) {
            writeRecord(errorResponse(null, "parse", "Failed to parse command: " + e.getMessage()));
            return;
        }

        String id = cmd.get("id") instanceof String s ? s : null;
        String type = cmd.get("type") instanceof String s ? s : "";

        try {
            switch (type) {
                case "prompt" -> handlePrompt(id, cmd);
                case "steer" -> {
                    String msg = requireString(cmd, "message");
                    session.steer(msg);
                    writeRecord(successResponse(id, "steer", null));
                }
                case "follow_up" -> {
                    String msg = requireString(cmd, "message");
                    session.followUp(msg);
                    writeRecord(successResponse(id, "follow_up", null));
                }
                case "abort" -> {
                    session.abort();
                    writeRecord(successResponse(id, "abort", null));
                }
                case "get_state" -> writeRecord(successResponse(id, "get_state", session.stateSnapshot()));
                case "get_messages" -> writeRecord(successResponse(id, "get_messages",
                        Map.of("messages", AgentSessionEvent.unwrapMessages(session.messages()))));
                case "compact" -> {
                    int keep = cmd.get("keepRecent") instanceof Number n ? n.intValue() : 4;
                    var res = session.compact(keep);
                    writeRecord(successResponse(id, "compact", Map.of(
                            "compacted", res.compacted(),
                            "tokensBefore", res.tokensBefore()
                    )));
                }
                case "set_model" -> {
                    String modelId = requireString(cmd, "model");
                    String provider = cmd.get("provider") instanceof String s ? s : null;
                    String baseUrl = cmd.get("baseUrl") instanceof String s ? s : null;
                    var updated = session.switchModel(provider, modelId, baseUrl, null);
                    writeRecord(successResponse(id, "set_model", Map.of(
                            "model", updated.id(),
                            "provider", updated.provider(),
                            "baseUrl", updated.baseUrl()
                    )));
                }
                case "list_models" -> writeRecord(successResponse(id, "list_models", Map.of(
                        "current", session.model().id(),
                        "models", session.listAvailableModels()
                )));
                case "new_session" -> {
                    SessionManager fresh = sessionDir == null
                            ? SessionManager.inMemory(cwd)
                            : SessionManager.create(cwd, sessionDir);
                    session.newSession(fresh);
                    writeRecord(successResponse(id, "new_session", Map.of("sessionId", fresh.sessionId())));
                }
                default -> writeRecord(errorResponse(id, type.isEmpty() ? "unknown" : type, "Unknown command type: " + type));
            }
        } catch (Exception e) {
            writeRecord(errorResponse(id, type, e.getMessage()));
        }
    }

    private void handlePrompt(String id, Map<String, Object> cmd) {
        String message = requireString(cmd, "message");
        String behavior = cmd.get("streamingBehavior") instanceof String s ? s : "";
        if (session.isStreaming()) {
            if ("steer".equals(behavior)) {
                session.steer(message);
                writeRecord(successResponse(id, "prompt", Map.of("disposition", "queued")));
                return;
            } else if ("followUp".equals(behavior)) {
                session.followUp(message);
                writeRecord(successResponse(id, "prompt", Map.of("disposition", "queued")));
                return;
            }
            writeRecord(errorResponse(id, "prompt",
                    "Agent is already processing. Specify streamingBehavior ('steer' or 'followUp') or wait for agent_settled."));
            return;
        }
        session.prompt(message);
        writeRecord(successResponse(id, "prompt", Map.of("disposition", "started")));
    }

    private void writeRecord(Map<String, Object> record) {
        byte[] bytes = (PiJson.stringify(record) + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (writeLock) {
            try {
                out.write(bytes);
                out.flush();
            } catch (IOException ignored) {
            }
        }
    }

    private static String decodeLine(byte[] raw) {
        int len = raw.length;
        if (len > 0 && raw[len - 1] == '\r') {
            len--;
        }
        return new String(raw, 0, len, StandardCharsets.UTF_8);
    }

    private static String requireString(Map<String, Object> cmd, String field) {
        if (!(cmd.get(field) instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Missing required string field: " + field);
        }
        return s;
    }

    private static Map<String, Object> successResponse(String id, String command, Object data) {
        Map<String, Object> res = new LinkedHashMap<>();
        if (id != null) res.put("id", id);
        res.put("type", "response");
        res.put("command", command);
        res.put("success", true);
        if (data != null) res.put("data", data);
        return res;
    }

    private static Map<String, Object> errorResponse(String id, String command, String error) {
        Map<String, Object> res = new LinkedHashMap<>();
        if (id != null) res.put("id", id);
        res.put("type", "response");
        res.put("command", command);
        res.put("success", false);
        res.put("error", error == null ? "Unknown error" : error);
        return res;
    }
}
