package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pure read-only "glob" tool for finding workspace files by glob pattern.
 * Automatically ignores .git, node_modules, target, .idea, dist, build, .gradle.
 */
public final class GlobTool implements AgentTool {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "node_modules", "target", ".idea", "dist", "build", ".gradle"
    );
    private static final int DEFAULT_MAX_RESULTS = 200;
    private static final int HARD_MAX_RESULTS = 500;

    private final Path cwd;

    public GlobTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "glob";
    }

    @Override
    public String description() {
        return "Find files matching a glob pattern (e.g. '**/*.java', 'src/**/Test*.java'). "
                + "Read-only; automatically skips .git, node_modules, target, and build directories.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("pattern", Map.of("type", "string", "description", "Glob pattern such as '**/*.java' or '*.md'"));
        props.put("path", Map.of("type", "string", "description", "Optional subdirectory relative to cwd"));
        props.put("maxResults", Map.of("type", "integer", "description", "Max matching paths to return (default: 200, max: 500)"));
        return Map.of("type", "object", "properties", props, "required", List.of("pattern"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String pattern = args.get("pattern") == null ? null : String.valueOf(args.get("pattern")).trim();
        if (pattern == null || pattern.isBlank()) {
            return AgentToolResult.error("Missing required parameter: pattern");
        }
        String subPath = args.get("path") == null ? null : String.valueOf(args.get("path")).trim();
        Path root = (subPath == null || subPath.isBlank()) ? cwd : cwd.resolve(subPath).normalize();
        if (!Files.exists(root) || !Files.isDirectory(root)) {
            return AgentToolResult.error("Directory not found: " + (subPath == null ? cwd : subPath));
        }
        int maxResults = args.get("maxResults") instanceof Number n
                ? Math.max(1, Math.min(HARD_MAX_RESULTS, n.intValue()))
                : DEFAULT_MAX_RESULTS;

        String normalizedPattern = pattern.replace('\\', '/');
        PathMatcher primary = FileSystems.getDefault().getPathMatcher("glob:" + normalizedPattern);
        PathMatcher rootFallback = normalizedPattern.startsWith("**/")
                ? FileSystems.getDefault().getPathMatcher("glob:" + normalizedPattern.substring(3))
                : null;

        List<String> matches = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (signal != null && signal.isCancelled()) {
                    return FileVisitResult.TERMINATE;
                }
                if (!dir.equals(root)) {
                    String name = dir.getFileName().toString();
                    if (IGNORED_DIRS.contains(name)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (signal != null && signal.isCancelled()) {
                    return FileVisitResult.TERMINATE;
                }
                Path rel = root.relativize(file);
                Path unixRel = Path.of(rel.toString().replace('\\', '/'));
                if (primary.matches(unixRel) || (rootFallback != null && rootFallback.matches(unixRel))) {
                    Path displayRel = cwd.relativize(file.toAbsolutePath().normalize());
                    matches.add(displayRel.toString().replace('\\', '/'));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        Collections.sort(matches);
        if (matches.isEmpty()) {
            return AgentToolResult.text("No files matched pattern: " + pattern, Map.of("count", 0));
        }

        int total = matches.size();
        boolean truncated = total > maxResults;
        List<String> shown = truncated ? matches.subList(0, maxResults) : matches;

        StringBuilder sb = new StringBuilder();
        for (String m : shown) {
            sb.append(m).append('\n');
        }
        if (truncated) {
            sb.append("\n[Showing ").append(shown.size()).append(" of ").append(total)
                    .append(" matching files. Narrow your pattern or path to see more.]");
        }
        return AgentToolResult.text(
                sb.toString().trim(),
                Map.of("count", shown.size(), "total", total, "truncated", truncated)
        );
    }
}
