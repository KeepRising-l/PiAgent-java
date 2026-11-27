package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Pure read-only "grep" tool for searching file contents by regex or literal string.
 * Supports directory/glob filtering, context lines, binary skipping, and strict output caps.
 */
public final class GrepTool implements AgentTool {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "node_modules", "target", ".idea", "dist", "build", ".gradle"
    );
    private static final long MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final int DEFAULT_MAX_MATCHES = 100;
    private static final int HARD_MAX_MATCHES = 300;

    private final Path cwd;

    public GrepTool(Path cwd) {
        this.cwd = cwd.toAbsolutePath().normalize();
    }

    @Override
    public String name() {
        return "grep";
    }

    @Override
    public String description() {
        return "Search code/text files by regex or literal pattern. Supports directory/glob filtering, "
                + "line numbers, optional context lines, and built-in result limits. Read-only.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("pattern", Map.of("type", "string", "description", "Regex or literal text to search for"));
        props.put("path", Map.of("type", "string", "description", "Optional file or directory relative to cwd"));
        props.put("glob", Map.of("type", "string", "description", "Optional filename glob filter (e.g. '*.java', '*.ts')"));
        props.put("caseSensitive", Map.of("type", "boolean", "description", "Case-sensitive search (default: true)"));
        props.put("literal", Map.of("type", "boolean", "description", "Treat pattern as literal text instead of regex (default: false)"));
        props.put("contextLines", Map.of("type", "integer", "description", "Context lines before and after each match (0..5, default: 0)"));
        props.put("maxMatches", Map.of("type", "integer", "description", "Maximum matching lines to return (default: 100, max: 300)"));
        return Map.of("type", "object", "properties", props, "required", List.of("pattern"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String rawPattern = args.get("pattern") == null ? null : String.valueOf(args.get("pattern"));
        if (rawPattern == null || rawPattern.isEmpty()) {
            return AgentToolResult.error("Missing required parameter: pattern");
        }
        boolean caseSensitive = !(args.get("caseSensitive") instanceof Boolean b) || b;
        boolean literal = args.get("literal") instanceof Boolean b && b;
        int contextLines = args.get("contextLines") instanceof Number n
                ? Math.max(0, Math.min(5, n.intValue()))
                : 0;
        int maxMatches = args.get("maxMatches") instanceof Number n
                ? Math.max(1, Math.min(HARD_MAX_MATCHES, n.intValue()))
                : DEFAULT_MAX_MATCHES;

        Pattern compiled;
        try {
            int flags = caseSensitive ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            if (literal) {
                flags |= Pattern.LITERAL;
            }
            compiled = Pattern.compile(rawPattern, flags);
        } catch (PatternSyntaxException e) {
            return AgentToolResult.error("Invalid regex pattern: " + e.getMessage());
        }

        String subPath = args.get("path") == null ? null : String.valueOf(args.get("path")).trim();
        Path target = (subPath == null || subPath.isBlank()) ? cwd : cwd.resolve(subPath).normalize();
        if (!Files.exists(target)) {
            return AgentToolResult.error("Path not found: " + (subPath == null ? cwd : subPath));
        }

        String fileGlob = args.get("glob") == null ? null : String.valueOf(args.get("glob")).trim();
        PathMatcher fileMatcher = (fileGlob != null && !fileGlob.isBlank())
                ? FileSystems.getDefault().getPathMatcher("glob:" + fileGlob.replace('\\', '/'))
                : null;

        List<Path> filesToSearch = new ArrayList<>();
        if (Files.isRegularFile(target)) {
            filesToSearch.add(target);
        } else {
            Files.walkFileTree(target, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (signal != null && signal.isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (!dir.equals(target) && IGNORED_DIRS.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (signal != null && signal.isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.size() > MAX_FILE_BYTES) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (fileMatcher != null) {
                        Path nameOnly = file.getFileName();
                        Path rel = Path.of(target.relativize(file).toString().replace('\\', '/'));
                        if (!fileMatcher.matches(nameOnly) && !fileMatcher.matches(rel)) {
                            return FileVisitResult.CONTINUE;
                        }
                    }
                    filesToSearch.add(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }

        filesToSearch.sort(Path::compareTo);
        StringBuilder out = new StringBuilder();
        int matchCount = 0;
        boolean hitLimit = false;

        for (Path file : filesToSearch) {
            if (signal != null && signal.isCancelled()) {
                break;
            }
            if (hitLimit) {
                break;
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException ignored) {
                continue;
            }
            if (isBinary(bytes)) {
                continue;
            }
            String content = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
            String[] lines = content.split("\n", -1);
            String displayPath = displayPath(file);

            for (int i = 0; i < lines.length; i++) {
                if (compiled.matcher(lines[i]).find()) {
                    matchCount++;
                    if (contextLines > 0) {
                        int start = Math.max(0, i - contextLines);
                        int end = Math.min(lines.length - 1, i + contextLines);
                        for (int c = start; c <= end; c++) {
                            char sep = (c == i) ? ':' : '-';
                            out.append(displayPath).append(':').append(c + 1).append(sep).append(' ')
                                    .append(lines[c]).append('\n');
                        }
                        out.append("--\n");
                    } else {
                        out.append(displayPath).append(':').append(i + 1).append(": ")
                                .append(lines[i]).append('\n');
                    }
                    if (matchCount >= maxMatches) {
                        hitLimit = true;
                        break;
                    }
                }
            }
        }

        if (matchCount == 0) {
            return AgentToolResult.text("No matches found for pattern: " + rawPattern, Map.of("matches", 0));
        }

        Truncate.TruncationResult trunc = Truncate.truncateHead(
                out.toString().trim(), Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES
        );
        StringBuilder finalOut = new StringBuilder(trunc.content());
        if (hitLimit) {
            finalOut.append("\n\n[Reached maxMatches=").append(maxMatches).append(". Narrow your path, glob, or pattern.]");
        } else if (trunc.truncated()) {
            finalOut.append("\n\n[Output truncated by ").append(trunc.truncatedBy()).append(".]");
        }
        return AgentToolResult.text(finalOut.toString(), Map.of("matches", matchCount, "truncated", hitLimit || trunc.truncated()));
    }

    private String displayPath(Path file) {
        Path norm = file.toAbsolutePath().normalize();
        if (norm.startsWith(cwd)) {
            return cwd.relativize(norm).toString().replace('\\', '/');
        }
        return norm.toString().replace('\\', '/');
    }

    private static boolean isBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, 512);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }
}
