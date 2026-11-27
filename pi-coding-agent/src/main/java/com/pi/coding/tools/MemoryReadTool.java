package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;
import com.pi.coding.memory.MemoryEntry;
import com.pi.coding.memory.MemoryScope;
import com.pi.coding.memory.MemoryStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Built-in "memory_read" tool: reads the full body and metadata of a saved memory entry by id.
 */
public final class MemoryReadTool implements AgentTool {

    private final MemoryStore store;

    public MemoryReadTool(MemoryStore store) {
        this.store = store;
    }

    @Override
    public String name() {
        return "memory_read";
    }

    @Override
    public String description() {
        return "Read the full content of a saved long-term memory by its id.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", Map.of("type", "string", "description", "Memory id to read"));
        props.put("scope", Map.of("type", "string", "enum", List.of("project", "shared"),
                "description", "Optional scope filter (defaults to searching project first, then shared)"));
        return Map.of("type", "object", "properties", props, "required", List.of("id"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) {
        String id = args.get("id") == null ? null : String.valueOf(args.get("id"));
        String scopeRaw = args.get("scope") == null ? null : String.valueOf(args.get("scope"));
        try {
            MemoryScope scope = MemoryScope.parseOptional(scopeRaw);
            Optional<MemoryEntry> found = store.read(id, scope);
            if (found.isEmpty()) {
                return AgentToolResult.error("Memory not found: " + id + ". Use memory_search to inspect available memory ids.");
            }
            MemoryEntry e = found.get();
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(e.scope().wireValue()).append(":").append(e.id()).append("] ")
                    .append(e.title()).append('\n');
            sb.append("type: ").append(e.type()).append('\n');
            if (!e.tags().isEmpty()) {
                sb.append("tags: ").append(String.join(", ", e.tags())).append('\n');
            }
            if (e.updatedAt() != null && !e.updatedAt().isBlank()) {
                sb.append("updatedAt: ").append(e.updatedAt()).append('\n');
            }
            sb.append('\n').append(e.content());
            return AgentToolResult.text(
                    sb.toString(),
                    Map.of("id", e.id(), "scope", e.scope().wireValue(), "path", e.filePath().toString())
            );
        } catch (IllegalArgumentException e) {
            return AgentToolResult.error(e.getMessage());
        }
    }
}
