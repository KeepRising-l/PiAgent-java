package com.pi.coding.memory;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Storage contract for persistent long-term memories.
 * Decouples the 4 AgentTools and SystemPromptBuilder from the underlying backend
 * (Markdown files by default; replaceable with SQLite FTS / vector store later).
 */
public interface MemoryStore {

    Path projectDir();

    Path sharedDir();

    default boolean hasSharedScope() {
        return sharedDir() != null;
    }

    MemoryEntry save(
            MemoryScope scope,
            String id,
            String type,
            String title,
            List<String> tags,
            String content
    ) throws Exception;

    Optional<MemoryEntry> read(String id, MemoryScope scopeFilter);

    boolean delete(String id, MemoryScope scopeFilter) throws Exception;

    List<MemoryEntry> listAll();

    List<MemoryEntry.SearchMatch> search(
            String query,
            String typeFilter,
            String tagFilter,
            MemoryScope scopeFilter,
            int limit
    );

    /**
     * Formats an L1 progressive-disclosure index for SystemPromptBuilder.
     */
    String formatIndexForPrompt(int maxEntries, int maxChars);
}
