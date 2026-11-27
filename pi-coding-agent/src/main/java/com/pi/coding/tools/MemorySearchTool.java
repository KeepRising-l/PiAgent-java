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
import java.util.function.Consumer;

/**
 * Built-in "memory_search" tool: searches saved memories across project and shared scopes.
 */
public final class MemorySearchTool implements AgentTool {

    private final MemoryStore store;

    public MemorySearchTool(MemoryStore store) {
        this.store = store;
    }

    @Override
    public String name() {
        return "memory_search";
    }

    @Override
    public String description() {
        return "Search saved long-term memories by keywords, type, tag, or scope. "
                + "Returns ranked matching ids and snippets; call memory_read(id) for full text.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("query", Map.of("type", "string", "description", "Keywords to search in id, title, tags, and content"));
        props.put("type", Map.of("type", "string", "enum", List.of("preference", "project", "feedback", "reference"),
                "description", "Optional memory type filter"));
        props.put("tag", Map.of("type", "string", "description", "Optional single tag filter"));
        props.put("scope", Map.of("type", "string", "enum", List.of("all", "project", "shared"),
                "description", "Optional scope filter (default: all)"));
        props.put("limit", Map.of("type", "integer", "description", "Max results to return (default: 5, max: 20)"));
        return Map.of("type", "object", "properties", props);
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) {
        String query = args.get("query") == null ? null : String.valueOf(args.get("query"));
        String type = args.get("type") == null ? null : String.valueOf(args.get("type"));
        String tag = args.get("tag") == null ? null : String.valueOf(args.get("tag"));
        String scopeRaw = args.get("scope") == null ? null : String.valueOf(args.get("scope"));
        int limit = args.get("limit") instanceof Number n ? n.intValue() : 5;

        MemoryScope scope;
        try {
            scope = MemoryScope.parseOptional(scopeRaw);
        } catch (IllegalArgumentException e) {
            return AgentToolResult.error(e.getMessage());
        }

        List<MemoryEntry.SearchMatch> matches = store.search(query, type, tag, scope, limit);
        if (matches.isEmpty()) {
            return AgentToolResult.text("No matching memories found.", Map.of("count", 0));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Found ").append(matches.size()).append(" matching memor")
                .append(matches.size() == 1 ? "y" : "ies").append(":\n");
        for (MemoryEntry.SearchMatch match : matches) {
            MemoryEntry e = match.entry();
            sb.append("- [").append(e.scope().wireValue()).append(":").append(e.id()).append("] ")
                    .append("(").append(e.type()).append(") ").append(e.title());
            if (!e.tags().isEmpty()) {
                sb.append(" [tags: ").append(String.join(", ", e.tags())).append("]");
            }
            sb.append("\n  ").append(match.snippet()).append('\n');
        }
        return AgentToolResult.text(sb.toString().trim(), Map.of("count", matches.size()));
    }
}
