package com.pi.coding.core;

import com.pi.agent.model.AgentTool;
import com.pi.coding.memory.MemoryStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lean Pi-style system prompt builder:
 * - Short base instructions + active tools list + guidelines
 * - Discovers AGENTS.md / CLAUDE.md project context files
 * - Appends L1 skill index and L1 long-term memory index without bloating prompt with full bodies
 */
public final class SystemPromptBuilder {

    private SystemPromptBuilder() {
    }

    public static String build(Path cwd, List<AgentTool> tools, List<SkillLoader.Skill> skills, String customAppend) {
        return build(cwd, tools, skills, customAppend, null);
    }

    public static String build(
            Path cwd,
            List<AgentTool> tools,
            List<SkillLoader.Skill> skills,
            String customAppend,
            MemoryStore memoryStore
    ) {
        String osName = System.getProperty("os.name", "unknown");
        boolean isWindows = osName.toLowerCase(Locale.ROOT).contains("win");
        String shellName = isWindows ? "cmd.exe" : "bash";
        boolean hasMemoryTools = tools.stream().anyMatch(t -> "memory_save".equals(t.name()));

        StringBuilder sb = new StringBuilder();
        sb.append("You are an expert coding assistant operating inside pi-java.\n");
        sb.append("Available tools:\n");
        for (AgentTool tool : tools) {
            sb.append("- ").append(tool.name()).append(": ").append(tool.description()).append('\n');
        }
        sb.append("\nGuidelines:\n");
        sb.append("- Prefer glob and grep over bash find/dir/findstr for read-only file discovery and code search.\n");
        sb.append("- Prefer read over cat/head; examine files before editing them.\n");
        sb.append("- Use edit for surgical replacements and write for new files.\n");
        sb.append("- Use todo_write to track multi-step tasks and ask_user when requirements have key ambiguities.\n");
        sb.append("- Verify changes with bash tests or builds when appropriate.\n");
        if (isWindows) {
            sb.append("- The bash tool runs under Windows cmd.exe (use dir/findstr/type or python instead of Unix ls/grep/2>/dev/null).\n");
        }
        if (hasMemoryTools) {
            sb.append("- Use memory_save only for durable cross-session facts (user preferences, project conventions, recurring build/test pitfalls); avoid saving ephemeral task steps or raw file dumps.\n");
            sb.append("- Consult <available_memories> or call memory_search/memory_read when prior preferences or project knowledge may apply; remove stale entries with memory_delete.\n");
        }
        sb.append("- Be concise and strictly report only observed file paths, symbols, and command results.\n");

        List<Path> contextFiles = discoverContextFiles(cwd);
        if (!contextFiles.isEmpty()) {
            sb.append("\n# Project Context\n");
            for (Path file : contextFiles) {
                try {
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    sb.append("\n## ").append(file.toAbsolutePath().normalize()).append("\n\n");
                    sb.append(content).append("\n");
                } catch (Exception ignored) {
                }
            }
        }

        String skillSection = SkillLoader.formatForPrompt(skills);
        if (!skillSection.isBlank()) {
            sb.append("\n").append(skillSection).append("\n");
        }

        if (memoryStore != null) {
            String memorySection = memoryStore.formatIndexForPrompt(30, 2500);
            if (!memorySection.isBlank()) {
                sb.append("\n").append(memorySection).append("\n");
            }
        }

        if (customAppend != null && !customAppend.isBlank()) {
            sb.append("\n").append(customAppend).append("\n");
        }

        sb.append("\nOperating system: ").append(osName).append(" (shell: ").append(shellName).append(")");
        sb.append("\nCurrent date: ").append(LocalDate.now());
        sb.append("\nCurrent working directory: ").append(cwd.toAbsolutePath().normalize());
        return sb.toString();
    }

    private static List<Path> discoverContextFiles(Path cwd) {
        List<Path> found = new ArrayList<>();
        if (cwd == null) {
            return found;
        }
        Path norm = cwd.toAbsolutePath().normalize();
        for (String name : List.of("AGENTS.md", "CLAUDE.md")) {
            Path candidate = norm.resolve(name);
            if (Files.isRegularFile(candidate)) {
                found.add(candidate);
            }
        }
        return found;
    }
}
