package com.pi.coding.modes;

import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.coding.memory.MemoryEntry;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.AgentSessionEvent;
import com.pi.coding.session.SessionEntry;
import com.pi.coding.tools.TodoWriteTool;

import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Interactive terminal CLI mode over AgentSession with streaming output and slash commands.
 */
public final class InteractiveCliMode {

    private final AgentSession session;
    private final PrintStream out;

    public InteractiveCliMode(AgentSession session, PrintStream out) {
        this.session = session;
        this.out = out;
    }

    public void run(String initialPrompt) throws Exception {
        out.println("pi-java interactive mode. Type /help for commands, /exit to quit.");
        if (initialPrompt != null && !initialPrompt.isBlank()) {
            executePromptAndWait(initialPrompt);
        }

        Console console = System.console();
        Charset fallbackCharset = resolveStdinCharset();
        BufferedReader reader = console == null
                ? new BufferedReader(new InputStreamReader(System.in, fallbackCharset))
                : null;

        session.setUserQuestionHandler((toolCallId, question, options, signal) -> {
            out.println("\n[ask_user] " + question);
            for (int i = 0; i < options.size(); i++) {
                out.println("  " + (i + 1) + ". " + options.get(i));
            }
            out.print("Your answer" + (options.isEmpty() ? ": " : " (number or text): "));
            out.flush();
            String ans = console != null ? console.readLine() : reader.readLine();
            if (ans == null) {
                return "";
            }
            String t = ans.trim();
            if (!options.isEmpty()) {
                try {
                    int idx = Integer.parseInt(t);
                    if (idx >= 1 && idx <= options.size()) {
                        return options.get(idx - 1);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            return t;
        });

        while (true) {
            out.print("\npi> ");
            out.flush();
            String line = console != null ? console.readLine() : reader.readLine();
            if (line == null) {
                break;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if ("/exit".equals(trimmed) || "/quit".equals(trimmed)) {
                break;
            }
            if (handleSlashCommand(trimmed)) {
                continue;
            }
            executePromptAndWait(trimmed);
        }
    }

    private static Charset resolveStdinCharset() {
        String nativeEnc = System.getProperty("native.encoding");
        if (nativeEnc != null && !nativeEnc.isBlank()) {
            try {
                return Charset.forName(nativeEnc);
            } catch (Exception ignored) {
            }
        }
        return StandardCharsets.UTF_8;
    }

    private boolean handleSlashCommand(String cmd) {
        if ("/help".equals(cmd)) {
            out.println("Commands: /model [id|list] | /todo | /memory | /state | /tree | /branch <entryId> | /compact | /exit");
            return true;
        }
        if ("/model".equals(cmd) || cmd.startsWith("/model ")) {
            String arg = cmd.length() > 6 ? cmd.substring(6).trim() : "";
            if (arg.isEmpty()) {
                out.println("Current model: " + session.model().id()
                        + " (provider=" + session.model().provider()
                        + ", baseUrl=" + session.model().baseUrl() + ")");
                out.println("Usage: /model <model-id>  |  /model list");
                return true;
            }
            if ("list".equalsIgnoreCase(arg)) {
                List<String> models = session.listAvailableModels();
                out.println("Available models (" + models.size() + "):");
                for (String m : models) {
                    String mark = m.equals(session.model().id()) ? " <-- active" : "";
                    out.println("  - " + m + mark);
                }
                return true;
            }
            String[] parts = arg.split("\\s+", 2);
            String targetModel = parts[0];
            String targetBaseUrl = parts.length > 1 ? parts[1].trim() : null;
            var updated = session.switchModel(null, targetModel, targetBaseUrl, null);
            out.println("Switched model to: " + updated.id() + " (baseUrl=" + updated.baseUrl() + ")");
            return true;
        }
        if ("/todo".equals(cmd)) {
            List<TodoWriteTool.TodoItem> items = session.todoStore().items();
            if (items.isEmpty()) {
                out.println("  (no session todos)");
            } else {
                for (TodoWriteTool.TodoItem item : items) {
                    out.println("  [" + item.status() + "] " + item.content());
                }
            }
            return true;
        }
        if ("/state".equals(cmd)) {
            out.println(session.stateSnapshot());
            return true;
        }
        if ("/memory".equals(cmd)) {
            var store = session.memoryStore();
            out.println("Project memory dir: " + store.projectDir());
            if (store.sharedDir() != null) {
                out.println("Shared memory dir:  " + store.sharedDir());
            }
            List<MemoryEntry> all = store.listAll();
            if (all.isEmpty()) {
                out.println("  (no saved memories)");
            } else {
                for (MemoryEntry e : all) {
                    String tags = e.tags().isEmpty() ? "" : " [tags: " + String.join(", ", e.tags()) + "]";
                    out.println("  [" + e.scope().wireValue() + ":" + e.id() + "] (" + e.type() + ") " + e.title() + tags);
                }
            }
            return true;
        }
        if ("/tree".equals(cmd)) {
            List<SessionEntry> all = session.sessionManager().allEntries();
            String leaf = session.sessionManager().leafId();
            for (SessionEntry e : all) {
                String marker = e.id().equals(leaf) ? " <-- leaf" : "";
                out.println("  [" + e.id() + "] " + e.getClass().getSimpleName() + marker);
            }
            return true;
        }
        if (cmd.startsWith("/branch ")) {
            String targetId = cmd.substring(8).trim();
            session.branch(targetId);
            out.println("Switched branch leaf to " + targetId);
            return true;
        }
        if ("/compact".equals(cmd)) {
            var res = session.compact(4);
            out.println(res.compacted() ? "Compacted! tokensBefore=" + res.tokensBefore() : "Nothing to compact.");
            return true;
        }
        return false;
    }

    private void executePromptAndWait(String prompt) throws InterruptedException {
        CountDownLatch settled = new CountDownLatch(1);
        final boolean[] inLine = {false};

        Runnable unsub = session.subscribe(event -> {
            if (event instanceof AgentSessionEvent.MessageUpdate mu) {
                AssistantMessageEvent ame = mu.assistantMessageEvent();
                if (ame instanceof AssistantMessageEvent.ThinkingStart) {
                    out.println("[thinking]");
                } else if (ame instanceof AssistantMessageEvent.ThinkingDelta td) {
                    out.print(td.delta());
                    out.flush();
                    inLine[0] = true;
                } else if (ame instanceof AssistantMessageEvent.ThinkingEnd) {
                    if (inLine[0]) {
                        out.println();
                        inLine[0] = false;
                    }
                    out.println();
                } else if (ame instanceof AssistantMessageEvent.TextDelta td) {
                    out.print(td.delta());
                    out.flush();
                    inLine[0] = true;
                }
            } else if (event instanceof AgentSessionEvent.ToolExecutionStart ts) {
                if (inLine[0]) {
                    out.println();
                    inLine[0] = false;
                }
                out.println("[tool:start] " + ts.toolName() + " " + ts.args());
            } else if (event instanceof AgentSessionEvent.ToolExecutionEnd te) {
                out.println("[tool:end] " + te.toolName()
                        + " (" + te.durationMs() + "ms" + (te.isError() ? ", ERROR" : "") + ")");
            } else if (event instanceof AgentSessionEvent.AutoRetryStart retry) {
                if (inLine[0]) {
                    out.println();
                    inLine[0] = false;
                }
                out.println("[retry " + retry.attempt() + "/" + retry.maxAttempts() + "] "
                        + retry.errorMessage() + " (waiting " + retry.delayMs() + "ms)");
            } else if (event instanceof AgentSessionEvent.CompactionStart cs) {
                if (inLine[0]) {
                    out.println();
                    inLine[0] = false;
                }
                out.println("[compaction:" + cs.reason() + "] Compacting older conversation...");
            } else if (event instanceof AgentSessionEvent.CompactionEnd ce) {
                out.println("[compaction:" + ce.reason() + "] "
                        + (ce.compacted()
                        ? "Done (tokensBefore=" + ce.tokensBefore() + (ce.willRetry() ? ", retrying..." : "") + ")"
                        : "Skipped"));
            } else if (event instanceof AgentSessionEvent.LoopGuardTriggered lg) {
                if (inLine[0]) {
                    out.println();
                    inLine[0] = false;
                }
                out.println("[loop-guard:" + lg.guardType() + "] " + lg.reason());
            } else if (event instanceof AgentSessionEvent.MessageEnd me) {
                if (inLine[0]) {
                    out.println();
                    inLine[0] = false;
                }
                reportTerminalAssistantStatus(me.message(), out);
            } else if (event instanceof AgentSessionEvent.AgentSettled) {
                settled.countDown();
            }
        });

        try {
            session.prompt(prompt);
            settled.await();
        } finally {
            unsub.run();
        }
    }

    static void reportTerminalAssistantStatus(Object message, PrintStream out) {
        if (!(message instanceof Map<?, ?> m) || !"assistant".equals(m.get("role"))) {
            return;
        }
        Object stopReason = m.get("stopReason");
        if ("length".equals(stopReason)) {
            out.println("[truncated] Response hit max_tokens limit (stopReason=length).");
        } else if ("error".equals(stopReason)) {
            Object err = m.get("errorMessage");
            out.println("[error] " + (err != null ? err : "Unknown provider error"));
        } else if ("aborted".equals(stopReason)) {
            Object err = m.get("errorMessage");
            out.println("[aborted] " + (err != null ? err : "Request aborted"));
        }
    }
}
