package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "edit" tool mirroring Pi's packages/coding-agent/src/core/tools/edit.ts:
 * - Supports multiple targeted edits[] against the original file in a single call
 * - Rejects 0 matches, ambiguous (>1) matches, or overlapping edits
 * - Serializes writes per file via FileMutationQueue
 * - Returns a concise diff in details for UI/RPC rendering
 */
public final class EditTool implements AgentTool {

    private final Path cwd;

    public EditTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "edit";
    }

    @Override
    public String description() {
        return "Edit a file by replacing exact text. Supports multiple non-overlapping edits in one call via edits[]. "
                + "Each oldText must match uniquely in the original file.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> editItem = Map.of(
                "type", "object",
                "properties", Map.of(
                        "oldText", Map.of("type", "string", "description", "Exact text to find and replace (must be unique)"),
                        "newText", Map.of("type", "string", "description", "Replacement text")
                ),
                "required", List.of("oldText", "newText")
        );
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("path", Map.of("type", "string", "description", "Path to the file to edit"));
        props.put("edits", Map.of("type", "array", "items", editItem, "description", "One or more targeted non-overlapping replacements"));
        return Map.of("type", "object", "properties", props, "required", List.of("path", "edits"));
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
        List<EditPair> edits = parseEdits(args);
        if (edits.isEmpty()) {
            return AgentToolResult.error("Missing edits: provide edits=[{oldText, newText}]");
        }

        Path resolved = cwd.resolve(rawPath).normalize();
        return FileMutationQueue.withLock(resolved, () -> {
            if (!Files.exists(resolved) || !Files.isRegularFile(resolved)) {
                return AgentToolResult.error("File not found: " + rawPath);
            }
            String rawContent = Files.readString(resolved, StandardCharsets.UTF_8);
            String lineEnding = rawContent.contains("\r\n") ? "\r\n" : "\n";
            String normalized = rawContent.replace("\r\n", "\n");

            List<MatchedSpan> spans = new ArrayList<>();
            for (int i = 0; i < edits.size(); i++) {
                EditPair edit = edits.get(i);
                String oldNorm = edit.oldText.replace("\r\n", "\n");
                String newNorm = edit.newText.replace("\r\n", "\n");
                if (oldNorm.isEmpty()) {
                    return AgentToolResult.error("edits[" + i + "].oldText must not be empty");
                }
                int firstIdx = normalized.indexOf(oldNorm);
                if (firstIdx < 0) {
                    return AgentToolResult.error("Could not find exact text in " + rawPath + " for edits[" + i + "]");
                }
                int secondIdx = normalized.indexOf(oldNorm, firstIdx + 1);
                if (secondIdx >= 0) {
                    return AgentToolResult.error("Ambiguous match in " + rawPath + " for edits[" + i + "]: matched multiple occurrences. Provide more context.");
                }
                spans.add(new MatchedSpan(i, firstIdx, firstIdx + oldNorm.length(), oldNorm, newNorm));
            }

            spans.sort(Comparator.comparingInt(MatchedSpan::start));
            for (int i = 1; i < spans.size(); i++) {
                if (spans.get(i).start() < spans.get(i - 1).end()) {
                    return AgentToolResult.error("Overlapping edits detected between edits["
                            + spans.get(i - 1).index() + "] and edits[" + spans.get(i).index() + "]. Merge them into one edit.");
                }
            }

            StringBuilder updated = new StringBuilder(normalized.length());
            int cursor = 0;
            for (MatchedSpan span : spans) {
                updated.append(normalized, cursor, span.start());
                updated.append(span.newText());
                cursor = span.end();
            }
            updated.append(normalized, cursor, normalized.length());

            String updatedLf = updated.toString();
            if (updatedLf.equals(normalized)) {
                return AgentToolResult.error("No changes made to " + rawPath + ": replacement matches existing text.");
            }

            String finalDisk = "\r\n".equals(lineEnding) ? updatedLf.replace("\n", "\r\n") : updatedLf;
            Files.writeString(resolved, finalDisk, StandardCharsets.UTF_8);

            int firstChangedLine = lineNumberAt(normalized, spans.get(0).start());
            String diff = buildSimpleDiff(normalized, updatedLf);

            Map<String, Object> details = Map.of(
                    "path", resolved.toString(),
                    "diff", diff,
                    "firstChangedLine", firstChangedLine,
                    "editCount", spans.size()
            );
            return AgentToolResult.text("Successfully replaced " + spans.size() + " block(s) in " + rawPath, details);
        });
    }

    private static List<EditPair> parseEdits(Map<String, Object> args) {
        List<EditPair> out = new ArrayList<>();
        if (args.get("edits") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m
                        && m.get("oldText") instanceof String oldText
                        && m.get("newText") instanceof String newText) {
                    out.add(new EditPair(oldText, newText));
                }
            }
        } else if (args.get("oldText") instanceof String oldText && args.get("newText") instanceof String newText) {
            out.add(new EditPair(oldText, newText));
        }
        return out;
    }

    private static int lineNumberAt(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String buildSimpleDiff(String before, String after) {
        String[] oldLines = before.split("\n", -1);
        String[] newLines = after.split("\n", -1);
        int prefix = 0;
        while (prefix < oldLines.length && prefix < newLines.length && oldLines[prefix].equals(newLines[prefix])) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < (oldLines.length - prefix) && suffix < (newLines.length - prefix)
                && oldLines[oldLines.length - 1 - suffix].equals(newLines[newLines.length - 1 - suffix])) {
            suffix++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("@@ -").append(prefix + 1).append(" +").append(prefix + 1).append(" @@\n");
        for (int i = prefix; i < oldLines.length - suffix; i++) {
            sb.append("- ").append(oldLines[i]).append('\n');
        }
        for (int i = prefix; i < newLines.length - suffix; i++) {
            sb.append("+ ").append(newLines[i]).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    private record EditPair(String oldText, String newText) {
    }

    private record MatchedSpan(int index, int start, int end, String oldText, String newText) {
    }
}
