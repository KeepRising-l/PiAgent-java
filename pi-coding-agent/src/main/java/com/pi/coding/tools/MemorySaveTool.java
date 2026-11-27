package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;
import com.pi.coding.memory.MemoryEntry;
import com.pi.coding.memory.MemoryScope;
import com.pi.coding.memory.MemoryStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "memory_save" tool: creates or updates (upserts) a persistent long-term memory entry.
 */
public final class MemorySaveTool implements AgentTool {

    private final MemoryStore store;

    public MemorySaveTool(MemoryStore store) {
        this.store = store;
    }

    @Override
    public String name() {
        return "memory_save";
    }

    @Override
    public String description() {
        return "Save or update a durable long-term memory (user preference, project convention, feedback, or reference). "
                + "Uses id for upsert so updating the same id replaces older info cleanly. "
                + "Supports scope='project' (default) or scope='shared' when a shared memory directory is configured.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", Map.of("type", "string", "description", "Stable lowercase kebab-case slug (e.g. 'java-style', 'build-tips')"));
        props.put("title", Map.of("type", "string", "description", "Short one-line summary title"));
        props.put("type", Map.of("type", "string", "enum", List.of("preference", "project", "feedback", "reference"),
                "description", "Memory category (default: project)"));
        props.put("tags", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "Optional keyword tags for search"));
        props.put("scope", Map.of("type", "string", "enum", List.of("project", "shared"),
                "description", "Target scope: 'project' (default) or 'shared' (cross-project)"));
        props.put("content", Map.of("type", "string", "description", "Concise Markdown body (max 4KB)"));
        return Map.of("type", "object", "properties", props, "required", List.of("id", "title", "content"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String id = asString(args.get("id"));
        String title = asString(args.get("title"));
        String type = asString(args.get("type"));
        String content = asString(args.get("content"));
        String scopeRaw = asString(args.get("scope"));
        List<String> tags = asStringList(args.get("tags"));

        try {
            MemoryScope scope = MemoryScope.parseOptional(scopeRaw);
            MemoryEntry saved = store.save(scope, id, type, title, tags, content);
            Map<String, Object> details = Map.of(
                    "id", saved.id(),
                    "scope", saved.scope().wireValue(),
                    "type", saved.type(),
                    "path", saved.filePath().toString()
            );
            return AgentToolResult.text(
                    "Saved memory [" + saved.scope().wireValue() + ":" + saved.id() + "] (" + saved.type() + "): " + saved.title(),
                    details
            );
        } catch (IllegalArgumentException e) {
            return AgentToolResult.error(e.getMessage());
        }
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static List<String> asStringList(Object o) {
        if (o instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        }
        return List.of();
    }
}
