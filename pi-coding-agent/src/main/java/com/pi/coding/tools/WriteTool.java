package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "write" tool: creates parent directories and writes UTF-8 content
 * serialized through FileMutationQueue.
 */
public final class WriteTool implements AgentTool {

    private final Path cwd;

    public WriteTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "write";
    }

    @Override
    public String description() {
        return "Write content to a file. Creates the file if it does not exist, overwrites if it does, and creates parent directories automatically.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", Map.of("type", "string", "description", "Path to the file to write (relative or absolute)"));
        props.put("content", Map.of("type", "string", "description", "Content to write to the file"));
        return Map.of("type", "object", "properties", props, "required", List.of("path", "content"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String rawPath = args.get("path") == null ? null : String.valueOf(args.get("path"));
        if (rawPath == null || rawPath.isBlank()) {
            return AgentToolResult.error("Missing required parameter: path");
        }
        if (!(args.get("content") instanceof String content)) {
            return AgentToolResult.error("Missing required parameter: content");
        }
        Path resolved = cwd.resolve(rawPath).normalize();

        return FileMutationQueue.withLock(resolved, () -> {
            if (resolved.getParent() != null) {
                Files.createDirectories(resolved.getParent());
            }
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            Files.write(resolved, bytes);
            return AgentToolResult.text(
                    "Successfully wrote " + bytes.length + " bytes to " + rawPath,
                    Map.of("path", resolved.toString(), "bytes", bytes.length)
            );
        });
    }
}
