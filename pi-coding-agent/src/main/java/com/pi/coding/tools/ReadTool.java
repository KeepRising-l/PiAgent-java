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
 * Built-in "read" tool: reads file contents with 1-indexed offset/limit and head truncation.
 */
public final class ReadTool implements AgentTool {

    private final Path cwd;

    public ReadTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "read";
    }

    @Override
    public String description() {
        return "Read the contents of a file. Output is truncated to "
                + Truncate.DEFAULT_MAX_LINES + " lines or "
                + Truncate.formatSize(Truncate.DEFAULT_MAX_BYTES)
                + ". Use offset and limit for large files.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", Map.of("type", "string", "description", "Path to the file to read (relative or absolute)"));
        props.put("offset", Map.of("type", "integer", "description", "Line number to start reading from (1-indexed)"));
        props.put("limit", Map.of("type", "integer", "description", "Maximum number of lines to read"));
        return Map.of("type", "object", "properties", props, "required", List.of("path"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String rawPath = asString(args.get("path"));
        if (rawPath == null || rawPath.isBlank()) {
            return AgentToolResult.error("Missing required parameter: path");
        }
        Path resolved = cwd.resolve(rawPath).normalize();
        if (!Files.exists(resolved) || !Files.isRegularFile(resolved)) {
            return AgentToolResult.error("File not found: " + rawPath);
        }

        String content = Files.readString(resolved, StandardCharsets.UTF_8);
        String[] allLines = content.split("\n", -1);
        int totalLines = allLines.length;

        int offset = asInt(args.get("offset"), 1);
        if (offset < 1) {
            offset = 1;
        }
        if (offset > totalLines) {
            return AgentToolResult.error("Offset " + offset + " is beyond end of file (" + totalLines + " lines total)");
        }

        int startIdx = offset - 1;
        Integer limitOpt = args.get("limit") instanceof Number n ? n.intValue() : null;
        int endIdx = limitOpt != null ? Math.min(totalLines, startIdx + Math.max(1, limitOpt)) : totalLines;

        StringBuilder slice = new StringBuilder();
        for (int i = startIdx; i < endIdx; i++) {
            if (i > startIdx) {
                slice.append('\n');
            }
            slice.append(allLines[i]);
        }

        Truncate.TruncationResult trunc = Truncate.truncateHead(
                slice.toString(), Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES
        );

        StringBuilder out = new StringBuilder(trunc.content());
        int shownEndLine = startIdx + trunc.outputLines();
        if (trunc.truncated()) {
            out.append("\n\n[Showing lines ").append(offset).append("-").append(shownEndLine)
                    .append(" of ").append(totalLines)
                    .append(" (truncated by ").append(trunc.truncatedBy()).append("). ")
                    .append("Use offset=").append(shownEndLine + 1).append(" to continue.]");
        } else if (endIdx < totalLines) {
            int remaining = totalLines - endIdx;
            out.append("\n\n[").append(remaining).append(" more lines in file. Use offset=")
                    .append(endIdx + 1).append(" to continue.]");
        }

        Map<String, Object> details = Map.of(
                "path", resolved.toString(),
                "totalLines", totalLines,
                "truncated", trunc.truncated()
        );
        return AgentToolResult.text(out.toString(), details);
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static int asInt(Object o, int fallback) {
        return o instanceof Number n ? n.intValue() : fallback;
    }
}
