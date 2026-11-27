package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Built-in "bash" tool: executes shell commands in cwd, streams partial output,
 * supports CancellationToken abort, and applies tail truncation for large outputs.
 */
public final class BashTool implements AgentTool {

    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final int DEFAULT_TIMEOUT_SEC = 120;

    private final Path cwd;

    public BashTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "bash";
    }

    @Override
    public String description() {
        return "Execute a shell command in the working directory. Output is tail-truncated to the last "
                + Truncate.DEFAULT_MAX_LINES + " lines or "
                + Truncate.formatSize(Truncate.DEFAULT_MAX_BYTES) + ".";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("command", Map.of("type", "string", "description", "Command to execute"));
        props.put("timeout", Map.of("type", "integer", "description", "Optional timeout in seconds"));
        return Map.of("type", "object", "properties", props, "required", List.of("command"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String command = args.get("command") == null ? null : String.valueOf(args.get("command"));
        if (command == null || command.isBlank()) {
            return AgentToolResult.error("Missing required parameter: command");
        }
        int timeoutSec = args.get("timeout") instanceof Number n ? Math.max(1, n.intValue()) : DEFAULT_TIMEOUT_SEC;

        if (signal != null && signal.isCancelled()) {
            return AgentToolResult.error("Command aborted");
        }

        List<String> shellCmd = IS_WINDOWS
                ? List.of("cmd.exe", "/c", command)
                : List.of("bash", "-lc", command);

        ProcessBuilder pb = new ProcessBuilder(shellCmd);
        pb.directory(cwd.toFile());
        pb.redirectErrorStream(true);
        Process process = pb.start();

        Runnable cancelHook = signal != null ? signal.onCancel(process::destroyForcibly) : null;
        StringBuilder output = new StringBuilder();

        try {
            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (output) {
                            if (!output.isEmpty()) {
                                output.append('\n');
                            }
                            output.append(line);
                        }
                        if (onUpdate != null) {
                            Truncate.TruncationResult partial = Truncate.truncateTail(
                                    output.toString(), Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES
                            );
                            onUpdate.accept(AgentToolResult.text(partial.content()));
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "pi-bash-reader");
            readerThread.start();

            boolean finished = process.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                readerThread.join(1000);
                return AgentToolResult.error("Command timed out after " + timeoutSec + "s\n" + output);
            }
            readerThread.join(2000);

            if (signal != null && signal.isCancelled()) {
                return AgentToolResult.error("Command aborted\n" + output);
            }

            int exitCode = process.exitValue();
            Truncate.TruncationResult trunc = Truncate.truncateTail(
                    output.toString(), Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES
            );
            String text = trunc.content();
            if (trunc.truncated()) {
                text = "[Output truncated to last " + trunc.outputLines() + " of " + trunc.totalLines() + " lines]\n" + text;
            }
            if (text.isBlank()) {
                text = "(no output)";
            }

            Map<String, Object> details = Map.of(
                    "exitCode", exitCode,
                    "truncated", trunc.truncated()
            );
            if (exitCode != 0) {
                return new AgentToolResult(
                        List.of(new com.pi.ai.model.ContentBlock.TextContent(text + "\n\nCommand exited with code " + exitCode)),
                        details,
                        true,
                        false
                );
            }
            return AgentToolResult.text(text, details);
        } finally {
            if (cancelHook != null) {
                cancelHook.run();
            }
        }
    }
}
