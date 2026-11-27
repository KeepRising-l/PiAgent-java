package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.coding.memory.MemoryStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Factory for Pi's default coding tools (read, bash, edit, write) plus optional built-in memory tools.
 */
public final class CodingTools {

    private CodingTools() {
    }

    public static List<AgentTool> createCodingTools(Path cwd) {
        return createCodingTools(cwd, null, null, null, null);
    }

    public static List<AgentTool> createCodingTools(Path cwd, MemoryStore memoryStore) {
        return createCodingTools(cwd, memoryStore, null, null, null);
    }

    public static List<AgentTool> createCodingTools(
            Path cwd,
            MemoryStore memoryStore,
            TodoWriteTool.TodoStore todoStore,
            AskUserTool askUserTool,
            WebSearchTool.SearchConfig searchConfig
    ) {
        List<AgentTool> tools = new ArrayList<>();
        tools.add(new ReadTool(cwd));
        tools.add(new GlobTool(cwd));
        tools.add(new GrepTool(cwd));
        tools.add(new BashTool(cwd));
        tools.add(new EditTool(cwd));
        tools.add(new WriteTool(cwd));
        tools.add(new WebFetchTool());
        if (searchConfig != null) {
            tools.add(new WebSearchTool(searchConfig));
        }
        if (todoStore != null) {
            tools.add(new TodoWriteTool(todoStore));
        }
        if (askUserTool != null) {
            tools.add(askUserTool);
        }
        if (memoryStore != null) {
            tools.add(new MemorySaveTool(memoryStore));
            tools.add(new MemorySearchTool(memoryStore));
            tools.add(new MemoryReadTool(memoryStore));
            tools.add(new MemoryDeleteTool(memoryStore));
        }
        return List.copyOf(tools);
    }
}
