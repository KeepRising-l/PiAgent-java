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
        return createCodingTools(cwd, null);
    }

    public static List<AgentTool> createCodingTools(Path cwd, MemoryStore memoryStore) {
        List<AgentTool> tools = new ArrayList<>();
        tools.add(new ReadTool(cwd));
        tools.add(new BashTool(cwd));
        tools.add(new EditTool(cwd));
        tools.add(new WriteTool(cwd));
        if (memoryStore != null) {
            tools.add(new MemorySaveTool(memoryStore));
            tools.add(new MemorySearchTool(memoryStore));
            tools.add(new MemoryReadTool(memoryStore));
            tools.add(new MemoryDeleteTool(memoryStore));
        }
        return List.copyOf(tools);
    }
}
