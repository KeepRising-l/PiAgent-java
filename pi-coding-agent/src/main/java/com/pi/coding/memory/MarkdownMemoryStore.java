package com.pi.coding.memory;

import com.pi.coding.tools.FileMutationQueue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * File-backed Markdown + YAML frontmatter MemoryStore:
 * - Project scope: <cwd>/.pi/memory/<id>.md
 * - Optional shared scope: <sharedDir>/<id>.md (configured via --memory-dir or PI_MEMORY_DIR)
 * - Strict slug validation + canonical path containment check + FileMutationQueue locking
 */
public final class MarkdownMemoryStore implements MemoryStore {

    public static final int MAX_CONTENT_BYTES = 4 * 1024;
    public static final Set<String> VALID_TYPES = Set.of("preference", "project", "feedback", "reference");
    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");

    private final Path projectDir;
    private final Path sharedDir;

    public MarkdownMemoryStore(Path cwd, Path sharedMemoryDir) {
        this.projectDir = cwd.toAbsolutePath().normalize().resolve(".pi").resolve("memory");
        this.sharedDir = sharedMemoryDir == null ? null : sharedMemoryDir.toAbsolutePath().normalize();
    }

    @Override
    public Path projectDir() {
        return projectDir;
    }

    @Override
    public Path sharedDir() {
        return sharedDir;
    }

    @Override
    public MemoryEntry save(
            MemoryScope scope,
            String id,
            String type,
            String title,
            List<String> tags,
            String content
    ) throws Exception {
        MemoryScope targetScope = scope == null ? MemoryScope.PROJECT : scope;
        Path baseDir = resolveScopeDir(targetScope);
        String validId = validateId(id);
        String validType = normalizeType(type);
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: title");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: content");
        }
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        if (contentBytes.length > MAX_CONTENT_BYTES) {
            throw new IllegalArgumentException(
                    "Memory content exceeds maximum size (" + MAX_CONTENT_BYTES + " bytes, got "
                            + contentBytes.length + "). Keep long-term memories concise."
            );
        }

        String cleanTitle = sanitizeSingleLine(title);
        List<String> cleanTags = normalizeTags(tags);
        String updatedAt = Instant.now().toString();
        Path file = resolveEntryPath(baseDir, validId);
        MemoryEntry entry = new MemoryEntry(validId, targetScope, validType, cleanTitle, cleanTags, updatedAt, content.trim(), file);
        String serialized = serializeMarkdown(entry);

        return FileMutationQueue.withLock(file, () -> {
            Files.createDirectories(baseDir);
            Files.writeString(file, serialized, StandardCharsets.UTF_8);
            return entry;
        });
    }

    @Override
    public Optional<MemoryEntry> read(String id, MemoryScope scopeFilter) {
        String validId = validateId(id);
        if (scopeFilter != null) {
            if (scopeFilter == MemoryScope.SHARED && sharedDir == null) {
                return Optional.empty();
            }
            return readFromDir(resolveScopeDir(scopeFilter), scopeFilter, validId);
        }
        // Project memory takes precedence over shared memory when ids collide
        Optional<MemoryEntry> project = readFromDir(projectDir, MemoryScope.PROJECT, validId);
        if (project.isPresent() || sharedDir == null) {
            return project;
        }
        return readFromDir(sharedDir, MemoryScope.SHARED, validId);
    }

    @Override
    public boolean delete(String id, MemoryScope scopeFilter) throws Exception {
        String validId = validateId(id);
        if (scopeFilter != null) {
            Path baseDir = resolveScopeDir(scopeFilter);
            Path file = resolveEntryPath(baseDir, validId);
            return FileMutationQueue.withLock(file, () -> Files.deleteIfExists(file));
        }
        Path projFile = resolveEntryPath(projectDir, validId);
        if (Files.exists(projFile)) {
            return FileMutationQueue.withLock(projFile, () -> Files.deleteIfExists(projFile));
        }
        if (sharedDir != null) {
            Path sharedFile = resolveEntryPath(sharedDir, validId);
            if (Files.exists(sharedFile)) {
                return FileMutationQueue.withLock(sharedFile, () -> Files.deleteIfExists(sharedFile));
            }
        }
        return false;
    }

    @Override
    public List<MemoryEntry> listAll() {
        List<MemoryEntry> all = new ArrayList<>();
        all.addAll(loadDir(projectDir, MemoryScope.PROJECT));
        if (sharedDir != null && !sharedDir.equals(projectDir)) {
            all.addAll(loadDir(sharedDir, MemoryScope.SHARED));
        }
        all.sort(Comparator.comparing(MemoryEntry::updatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(MemoryEntry::id));
        return List.copyOf(all);
    }

    @Override
    public List<MemoryEntry.SearchMatch> search(
            String query,
            String typeFilter,
            String tagFilter,
            MemoryScope scopeFilter,
            int limit
    ) {
        int cappedLimit = Math.max(1, Math.min(20, limit <= 0 ? 5 : limit));
        String normType = (typeFilter == null || typeFilter.isBlank()) ? null : typeFilter.trim().toLowerCase(Locale.ROOT);
        String normTag = (tagFilter == null || tagFilter.isBlank()) ? null : tagFilter.trim().toLowerCase(Locale.ROOT);
        List<String> terms = tokenizeQuery(query);

        List<MemoryEntry.SearchMatch> matches = new ArrayList<>();
        for (MemoryEntry entry : listAll()) {
            if (scopeFilter != null && entry.scope() != scopeFilter) {
                continue;
            }
            if (normType != null && !entry.type().equalsIgnoreCase(normType)) {
                continue;
            }
            if (normTag != null && entry.tags().stream().noneMatch(t -> t.equalsIgnoreCase(normTag))) {
                continue;
            }

            if (terms.isEmpty()) {
                matches.add(new MemoryEntry.SearchMatch(entry, 1, buildSnippet(entry.content(), List.of())));
                continue;
            }

            int score = scoreEntry(entry, terms);
            if (score > 0) {
                matches.add(new MemoryEntry.SearchMatch(entry, score, buildSnippet(entry.content(), terms)));
            }
        }

        matches.sort(Comparator.comparingInt(MemoryEntry.SearchMatch::score).reversed()
                .thenComparing(m -> m.entry().updatedAt(), Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(m -> m.entry().id()));

        if (matches.size() > cappedLimit) {
            return List.copyOf(matches.subList(0, cappedLimit));
        }
        return List.copyOf(matches);
    }

    @Override
    public String formatIndexForPrompt(int maxEntries, int maxChars) {
        List<MemoryEntry> entries = listAll();
        if (entries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Saved long-term memories (use memory_read or memory_search to inspect details):\n");
        sb.append("<available_memories>\n");
        int count = 0;
        for (MemoryEntry e : entries) {
            if (count >= maxEntries) {
                sb.append("  ... (").append(entries.size() - count).append(" more; use memory_search)\n");
                break;
            }
            StringBuilder line = new StringBuilder();
            line.append("  - [").append(e.scope().wireValue()).append(":").append(e.id()).append("] ")
                    .append("(").append(e.type()).append(") ")
                    .append(e.title());
            if (!e.tags().isEmpty()) {
                line.append(" [tags: ").append(String.join(", ", e.tags())).append("]");
            }
            line.append('\n');
            if (sb.length() + line.length() + 24 > maxChars) {
                sb.append("  ... (truncated; use memory_search)\n");
                break;
            }
            sb.append(line);
            count++;
        }
        sb.append("</available_memories>");
        return sb.toString();
    }

    private Path resolveScopeDir(MemoryScope scope) {
        if (scope == MemoryScope.SHARED) {
            if (sharedDir == null) {
                throw new IllegalArgumentException(
                        "Shared memory scope is not configured. Start pi-java with --memory-dir <dir> "
                                + "(or set PI_MEMORY_DIR), or use scope='project'."
                );
            }
            return sharedDir;
        }
        return projectDir;
    }

    private static String validateId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: id");
        }
        String trimmed = id.trim();
        if (!ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid memory id '" + trimmed + "'. Use lowercase kebab-case matching ^[a-z0-9][a-z0-9_-]{0,63}$."
            );
        }
        return trimmed;
    }

    private static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return "project";
        }
        String lower = type.trim().toLowerCase(Locale.ROOT);
        if (!VALID_TYPES.contains(lower)) {
            throw new IllegalArgumentException(
                    "Invalid memory type '" + type + "'. Allowed: preference, project, feedback, reference."
            );
        }
        return lower;
    }

    private static List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        Set<String> dedup = new LinkedHashSet<>();
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                dedup.add(sanitizeSingleLine(tag).replace(",", "").toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(dedup);
    }

    private static String sanitizeSingleLine(String s) {
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static Path resolveEntryPath(Path baseDir, String validId) {
        Path resolved = baseDir.resolve(validId + ".md").toAbsolutePath().normalize();
        if (!resolved.startsWith(baseDir)) {
            throw new IllegalArgumentException("Resolved memory path escapes memory directory");
        }
        return resolved;
    }

    private static Optional<MemoryEntry> readFromDir(Path dir, MemoryScope scope, String validId) {
        Path file = resolveEntryPath(dir, validId);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        return parseFile(file, scope);
    }

    private static List<MemoryEntry> loadDir(Path dir, MemoryScope scope) {
        List<MemoryEntry> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return out;
        }
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".md")) {
                    parseFile(p, scope).ifPresent(out::add);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static Optional<MemoryEntry> parseFile(Path file, MemoryScope scope) {
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
            String fallbackId = file.getFileName().toString().replaceFirst("\\.md$", "");
            String id = fallbackId;
            String type = "project";
            String title = fallbackId;
            List<String> tags = List.of();
            String updatedAt = "";
            String body = raw.trim();

            if (raw.startsWith("---\n")) {
                int endIdx = raw.indexOf("\n---\n", 4);
                int closeLen = 5;
                if (endIdx < 0 && raw.endsWith("\n---")) {
                    endIdx = raw.length() - 4;
                    closeLen = 4;
                }
                if (endIdx >= 0) {
                    String fm = raw.substring(4, endIdx);
                    for (String line : fm.split("\n")) {
                        int colon = line.indexOf(':');
                        if (colon <= 0) {
                            continue;
                        }
                        String key = line.substring(0, colon).trim();
                        String val = line.substring(colon + 1).trim();
                        switch (key) {
                            case "id" -> {
                                if (!val.isBlank()) id = val;
                            }
                            case "type" -> {
                                if (!val.isBlank()) type = val;
                            }
                            case "title" -> {
                                if (!val.isBlank()) title = val;
                            }
                            case "updatedAt" -> updatedAt = val;
                            case "tags" -> tags = parseTags(val);
                            default -> {
                            }
                        }
                    }
                    body = raw.substring(Math.min(raw.length(), endIdx + closeLen)).trim();
                }
            }
            return Optional.of(new MemoryEntry(id, scope, type, title, tags, updatedAt, body, file));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static List<String> parseTags(String raw) {
        String s = raw.trim();
        if (s.startsWith("[") && s.endsWith("]")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return List.copyOf(out);
    }

    private static String serializeMarkdown(MemoryEntry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n");
        sb.append("id: ").append(entry.id()).append('\n');
        sb.append("type: ").append(entry.type()).append('\n');
        sb.append("title: ").append(entry.title()).append('\n');
        sb.append("tags: [").append(String.join(", ", entry.tags())).append("]\n");
        sb.append("updatedAt: ").append(entry.updatedAt()).append('\n');
        sb.append("---\n\n");
        sb.append(entry.content()).append('\n');
        return sb.toString();
    }

    private static List<String> tokenizeQuery(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        for (String part : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!part.isBlank()) {
                terms.add(part);
            }
        }
        return terms;
    }

    private static int scoreEntry(MemoryEntry entry, List<String> terms) {
        String idLower = entry.id().toLowerCase(Locale.ROOT);
        String titleLower = entry.title().toLowerCase(Locale.ROOT);
        String contentLower = entry.content().toLowerCase(Locale.ROOT);
        List<String> tagsLower = entry.tags().stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();

        int score = 0;
        for (String term : terms) {
            if (idLower.equals(term)) {
                score += 10;
            } else if (idLower.contains(term)) {
                score += 6;
            }
            if (titleLower.contains(term)) {
                score += 5;
            }
            if (tagsLower.stream().anyMatch(t -> t.contains(term))) {
                score += 4;
            }
            if (contentLower.contains(term)) {
                score += 2;
            }
        }
        return score;
    }

    private static String buildSnippet(String content, List<String> terms) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String flat = content.replace('\r', ' ').replace('\n', ' ').trim();
        int maxLen = 180;
        if (flat.length() <= maxLen) {
            return flat;
        }
        String lower = flat.toLowerCase(Locale.ROOT);
        int hit = -1;
        for (String term : terms) {
            int idx = lower.indexOf(term);
            if (idx >= 0) {
                hit = idx;
                break;
            }
        }
        if (hit < 0 || hit < 60) {
            return flat.substring(0, maxLen) + "...";
        }
        int start = Math.max(0, hit - 40);
        int end = Math.min(flat.length(), start + maxLen);
        return (start > 0 ? "..." : "") + flat.substring(start, end) + (end < flat.length() ? "..." : "");
    }
}
