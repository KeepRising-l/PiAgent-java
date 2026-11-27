package com.pi.coding.memory;

import com.pi.agent.model.AgentMessage;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.coding.core.SystemPromptBuilder;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.RecoveryConfig;
import com.pi.coding.session.SessionManager;
import com.pi.coding.tools.CodingTools;
import com.pi.coding.tools.MemoryDeleteTool;
import com.pi.coding.tools.MemoryReadTool;
import com.pi.coding.tools.MemorySaveTool;
import com.pi.coding.tools.MemorySearchTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemorySystemTest {

    @TempDir
    Path tempDir;

    @Test
    void supportsProjectAndSharedScopesWithUpsertPrecedenceAndDelete() throws Exception {
        Path projectCwd = tempDir.resolve("proj");
        Path sharedDir = tempDir.resolve("shared-memory");
        Files.createDirectories(projectCwd);

        MarkdownMemoryStore store = new MarkdownMemoryStore(projectCwd, sharedDir);
        MemorySaveTool save = new MemorySaveTool(store);
        MemoryReadTool read = new MemoryReadTool(store);
        MemorySearchTool search = new MemorySearchTool(store);
        MemoryDeleteTool delete = new MemoryDeleteTool(store);

        // Save shared preference
        AgentToolResult sharedRes = save.execute("1", Map.of(
                "id", "java-style",
                "title", "全局 Java 风格",
                "type", "preference",
                "scope", "shared",
                "tags", List.of("java", "style"),
                "content", "Prefer Java 17 records over Lombok."
        ), null, null);
        assertFalse(sharedRes.isError());
        assertTrue(Files.exists(sharedDir.resolve("java-style.md")));

        // Save project memory with same id -> project overrides shared on unscoped read
        AgentToolResult projRes = save.execute("2", Map.of(
                "id", "java-style",
                "title", "项目 Java 风格覆盖",
                "type", "project",
                "scope", "project",
                "tags", List.of("java", "override"),
                "content", "This project uses standard Maven multi-module layout."
        ), null, null);
        assertFalse(projRes.isError());

        AgentToolResult unscopedRead = read.execute("3", Map.of("id", "java-style"), null, null);
        assertFalse(unscopedRead.isError());
        assertTrue(textOf(unscopedRead).contains("[project:java-style]"));
        assertTrue(textOf(unscopedRead).contains("Maven multi-module"));

        // Explicit shared scope read still accesses shared copy
        AgentToolResult sharedRead = read.execute("4", Map.of("id", "java-style", "scope", "shared"), null, null);
        assertFalse(sharedRead.isError());
        assertTrue(textOf(sharedRead).contains("[shared:java-style]"));
        assertTrue(textOf(sharedRead).contains("Java 17 records"));

        // Upsert updates existing shared memory without creating duplicates
        save.execute("5", Map.of(
                "id", "java-style",
                "title", "全局 Java 风格 v2",
                "type", "preference",
                "scope", "shared",
                "tags", List.of("java"),
                "content", "Updated preference v2."
        ), null, null);
        assertEquals(2, store.listAll().size());
        assertTrue(textOf(read.execute("6", Map.of("id", "java-style", "scope", "shared"), null, null))
                .contains("Updated preference v2."));

        // Search finds Chinese and English terms across both scopes
        AgentToolResult searchRes = search.execute("7", Map.of("query", "风格", "scope", "all"), null, null);
        assertFalse(searchRes.isError());
        assertTrue(textOf(searchRes).contains("Found 2 matching memories"));

        // Delete project override -> unscoped read falls back to shared memory
        AgentToolResult delRes = delete.execute("8", Map.of("id", "java-style", "scope", "project"), null, null);
        assertFalse(delRes.isError());
        assertTrue(textOf(read.execute("9", Map.of("id", "java-style"), null, null))
                .contains("[shared:java-style]"));
    }

    @Test
    void enforcesPathSafetySizeLimitAndMissingSharedScopeError() throws Exception {
        Path projectCwd = tempDir.resolve("proj-only");
        Files.createDirectories(projectCwd);

        MarkdownMemoryStore store = new MarkdownMemoryStore(projectCwd, null);
        MemorySaveTool save = new MemorySaveTool(store);

        // Path traversal / invalid id blocked
        AgentToolResult traversal = save.execute("1", Map.of(
                "id", "../AGENTS",
                "title", "evil",
                "content", "pwned"
        ), null, null);
        assertTrue(traversal.isError());
        assertTrue(textOf(traversal).contains("Invalid memory id"));

        // Unconfigured shared scope gives actionable error
        AgentToolResult noShared = save.execute("2", Map.of(
                "id", "prefs",
                "title", "prefs",
                "scope", "shared",
                "content", "hello"
        ), null, null);
        assertTrue(noShared.isError());
        assertTrue(textOf(noShared).contains("--memory-dir"));

        // Content over 4KB rejected
        AgentToolResult tooBig = save.execute("3", Map.of(
                "id", "huge",
                "title", "huge",
                "content", "a".repeat(MarkdownMemoryStore.MAX_CONTENT_BYTES + 10)
        ), null, null);
        assertTrue(tooBig.isError());
        assertTrue(textOf(tooBig).contains("exceeds maximum size"));
    }

    @Test
    void agentSessionSavesMemoryAndNextSessionPreloadsL1Index() {
        Path projectCwd = tempDir.resolve("e2e-proj");
        Path sharedDir = tempDir.resolve("e2e-shared");
        MarkdownMemoryStore store = new MarkdownMemoryStore(projectCwd, sharedDir);
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");

        // Session 1: model invokes memory_save
        FauxStreamFunction faux1 = new FauxStreamFunction()
                .enqueueResponse(assistantToolCall("tc1", "memory_save", Map.of(
                        "id", "windows-powershell",
                        "title", "PowerShell UTF-8 quoting",
                        "type", "feedback",
                        "scope", "shared",
                        "tags", List.of("windows", "powershell"),
                        "content", "Always quote \"-Dfile.encoding=UTF-8\" in PowerShell."
                )))
                .enqueueResponse(assistantText("Remembered PowerShell tip."));

        AgentSession session1 = new AgentSession(
                projectCwd, model, faux1, null, SessionManager.inMemory(projectCwd),
                List.of(), List.of(), null, RecoveryConfig.defaults(), store
        );
        session1.prompt("Remember to quote -Dfile.encoding=UTF-8 in PowerShell").join();

        // Session 2: fresh session automatically loads L1 index into SystemMessage
        String prompt = SystemPromptBuilder.build(
                projectCwd, CodingTools.createCodingTools(projectCwd, store), List.of(), null, store
        );
        assertTrue(prompt.contains("<available_memories>"));
        assertTrue(prompt.contains("[shared:windows-powershell] (feedback) PowerShell UTF-8 quoting"));

        FauxStreamFunction faux2 = new FauxStreamFunction()
                .enqueueResponse(assistantToolCall("tc2", "memory_read", Map.of("id", "windows-powershell")))
                .enqueueResponse(assistantText("Use quotes around -Dfile.encoding=UTF-8."));

        AgentSession session2 = new AgentSession(
                projectCwd, model, faux2, null, SessionManager.inMemory(projectCwd),
                List.of(), List.of(), null, RecoveryConfig.defaults(), store
        );
        List<AgentMessage> msgs = session2.prompt("How do I pass file.encoding?").join();
        boolean readToolSucceeded = msgs.stream().anyMatch(m -> m instanceof AgentMessage.LlmMessage llm
                && llm.message() instanceof Message.ToolResultMessage tr
                && !tr.isError()
                && tr.textContent().contains("-Dfile.encoding=UTF-8"));
        assertTrue(readToolSucceeded);
        assertEquals(1, session2.stateSnapshot().get("memoryCount"));
        assertEquals(sharedDir.toAbsolutePath().normalize().toString(), session2.stateSnapshot().get("sharedMemoryDir"));
    }

    private static String textOf(AgentToolResult res) {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock b : res.content()) {
            if (b instanceof ContentBlock.TextContent tc) {
                sb.append(tc.text());
            }
        }
        return sb.toString();
    }

    private static Message.AssistantMessage assistantToolCall(String id, String name, Map<String, Object> args) {
        return new Message.AssistantMessage(
                List.of(new ContentBlock.ToolCall(id, name, args)),
                "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.TOOL_USE, null, System.currentTimeMillis(), null
        );
    }

    private static Message.AssistantMessage assistantText(String text) {
        return new Message.AssistantMessage(
                List.of(new ContentBlock.TextContent(text)),
                "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
        );
    }
}
