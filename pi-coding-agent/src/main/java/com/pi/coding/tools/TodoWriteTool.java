package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Built-in "todo_write" tool: lightweight session-scoped task progress checklist
 * complementing cross-session persistent memory_* tools.
 */
public final class TodoWriteTool implements AgentTool {

    private static final Set<String> VALID_STATUSES = Set.of("pending", "in_progress", "completed", "cancelled");

    public record TodoItem(String id, String content, String status) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("content", content);
            m.put("status", status);
            return m;
        }
    }

    public static final class TodoStore {
        private List<TodoItem> items = List.of();
        private volatile Consumer<List<TodoItem>> onChange;

        public synchronized List<TodoItem> items() {
            return items;
        }

        public synchronized void replaceAll(List<TodoItem> updated) {
            this.items = List.copyOf(updated);
            Consumer<List<TodoItem>> listener = this.onChange;
            if (listener != null) {
                listener.accept(this.items);
            }
        }

        public synchronized void clear() {
            replaceAll(List.of());
        }

        public void onChange(Consumer<List<TodoItem>> listener) {
            this.onChange = listener;
        }
    }

    private final TodoStore store;

    public TodoWriteTool(TodoStore store) {
        this.store = store;
    }

    @Override
    public String name() {
        return "todo_write";
    }

    @Override
    public String description() {
        return "Create or update the in-session task progress checklist for multi-step work. "
                + "Pass the full ordered list of todos with status: pending | in_progress | completed | cancelled.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> itemProps = new LinkedHashMap<>();
        itemProps.put("id", Map.of("type", "string", "description", "Short unique step id (e.g. '1', '2')"));
        itemProps.put("content", Map.of("type", "string", "description", "Concise step description"));
        itemProps.put("status", Map.of("type", "string", "enum", List.of("pending", "in_progress", "completed", "cancelled")));

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("todos", Map.of(
                "type", "array",
                "items", Map.of("type", "object", "properties", itemProps, "required", List.of("content", "status")),
                "description", "Full ordered checklist replacing the previous list"
        ));
        return Map.of("type", "object", "properties", props, "required", List.of("todos"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) {
        if (!(args.get("todos") instanceof List<?> rawList)) {
            return AgentToolResult.error("Missing required array parameter: todos");
        }
        List<TodoItem> parsed = new ArrayList<>();
        int idx = 1;
        for (Object item : rawList) {
            if (!(item instanceof Map<?, ?> m)) {
                return AgentToolResult.error("Each item in todos must be an object with content and status");
            }
            String content = m.get("content") == null ? "" : String.valueOf(m.get("content")).trim();
            if (content.isBlank()) {
                return AgentToolResult.error("Todo item #" + idx + " is missing non-empty content");
            }
            String status = m.get("status") == null ? "pending" : String.valueOf(m.get("status")).trim().toLowerCase(Locale.ROOT);
            if (!VALID_STATUSES.contains(status)) {
                return AgentToolResult.error("Invalid todo status '" + status + "' (expected: pending, in_progress, completed, cancelled)");
            }
            String id = m.get("id") == null || String.valueOf(m.get("id")).isBlank()
                    ? String.valueOf(idx)
                    : String.valueOf(m.get("id")).trim();
            parsed.add(new TodoItem(id, content, status));
            idx++;
        }

        store.replaceAll(parsed);
        StringBuilder sb = new StringBuilder("Updated session checklist (" + parsed.size() + " items):\n");
        for (TodoItem item : parsed) {
            String mark = switch (item.status()) {
                case "completed" -> "[x]";
                case "in_progress" -> "[~]";
                case "cancelled" -> "[-]";
                default -> "[ ]";
            };
            sb.append(mark).append(' ').append(item.content()).append('\n');
        }
        return AgentToolResult.text(
                sb.toString().trim(),
                Map.of("todos", parsed.stream().map(TodoItem::toMap).toList())
        );
    }
}
