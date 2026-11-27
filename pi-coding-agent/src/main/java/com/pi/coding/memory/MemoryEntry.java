package com.pi.coding.memory;

import java.nio.file.Path;
import java.util.List;

/**
 * Immutable long-term memory record stored as Markdown with YAML frontmatter.
 */
public record MemoryEntry(
        String id,
        MemoryScope scope,
        String type,
        String title,
        List<String> tags,
        String updatedAt,
        String content,
        Path filePath
) {
    public MemoryEntry {
        tags = tags == null ? List.of() : List.copyOf(tags);
        type = (type == null || type.isBlank()) ? "project" : type;
        title = title == null ? id : title;
        content = content == null ? "" : content;
    }

    public record SearchMatch(MemoryEntry entry, int score, String snippet) {
    }
}
