package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;

import java.nio.file.Path;
import java.util.List;

/**
 * Factory for Pi's default 4 coding tools: read, bash, edit, write.
 */
public final class CodingTools {

    private CodingTools() {
    }

    public static List<AgentTool> createCodingTools(Path cwd) {
        return List.of(
                new ReadTool(cwd),
                new BashTool(cwd),
                new EditTool(cwd),
                new WriteTool(cwd)
        );
    }
}
