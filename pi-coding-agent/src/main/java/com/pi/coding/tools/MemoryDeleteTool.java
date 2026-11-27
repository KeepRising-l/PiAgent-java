package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;
import com.pi.coding.memory.MemoryScope;
import com.pi.coding.memory.MemoryStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "memory_delete" tool: deletes an outdated or incorrect long-term memory entry.
 */
public final class MemoryDeleteTool implements AgentTool {

    private final MemoryStore store;

    public MemoryDeleteTool(MemoryStore store) {
        this.store = store;
    }

    @Override
    public String name() {
        return "memory_delete";
    }

    @Override
    public String description() {
        return "Delete an outdated or incorrect long-term memory by its id.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", Map.of("type", "string", "description", "Memory id to delete"));
        props.put("scope", Map.of("type", "string", "enum", List.of("project", "shared"),
                "description", "Optional scope ('project' or 'shared')"));
        return Map.of("type", "object", "properties", props, "required", List.of("id"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String id = args.get("id") == null ? null : String.valueOf(args.get("id"));
        String scopeRaw = args.get("scope") == null ? null : String.valueOf(args.get("scope"));
        try {
            MemoryScope scope = MemoryScope.parseOptional(scopeRaw);
            boolean deleted = store.delete(id, scope);
            if (!deleted) {
                return AgentToolResult.error("Memory not found: " + id);
            }
            return AgentToolResult.text(
                    "Deleted memory: " + (scope == null ? id : scope.wireValue() + ":" + id),
                    Map.of("id", id, "deleted", true)
            );
        } catch (IllegalArgumentException e) {
            return AgentToolResult.error(e.getMessage());
        }
    }
}
