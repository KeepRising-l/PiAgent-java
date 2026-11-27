package com.pi.coding.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Progressive-disclosure Skill discovery (L1 index in prompt; model reads SKILL.md on demand via read tool).
 */
public final class SkillLoader {

    public record Skill(String name, String description, Path filePath) {
    }

    private SkillLoader() {
    }

    public static List<Skill> loadSkills(Path dir) {
        List<Skill> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return out;
        }
        try (var stream = Files.list(dir)) {
            for (Path sub : stream.toList()) {
                if (Files.isDirectory(sub)) {
                    Path skillFile = sub.resolve("SKILL.md");
                    if (Files.isRegularFile(skillFile)) {
                        out.add(parseSkill(sub.getFileName().toString(), skillFile));
                    }
                } else if (Files.isRegularFile(sub) && sub.getFileName().toString().endsWith(".md")) {
                    String baseName = sub.getFileName().toString().replaceFirst("\\.md$", "");
                    out.add(parseSkill(baseName, sub));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static String formatForPrompt(List<Skill> skills) {
        if (skills == null || skills.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("The following skills provide specialized instructions for specific tasks.\n");
        sb.append("Use the read tool to load a skill's file when the task matches its description.\n\n");
        sb.append("<available_skills>\n");
        for (Skill s : skills) {
            sb.append("  <skill>\n");
            sb.append("    <name>").append(s.name()).append("</name>\n");
            sb.append("    <description>").append(s.description()).append("</description>\n");
            sb.append("    <location>").append(s.filePath().toAbsolutePath().normalize()).append("</location>\n");
            sb.append("  </skill>\n");
        }
        sb.append("</available_skills>");
        return sb.toString();
    }

    private static Skill parseSkill(String fallbackName, Path file) {
        String name = fallbackName;
        String description = "";
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.startsWith("---")) {
                String[] lines = raw.split("\n", -1);
                for (int i = 1; i < lines.length; i++) {
                    String trimmed = lines[i].trim();
                    if ("---".equals(trimmed)) {
                        break;
                    }
                    if (trimmed.startsWith("name:")) {
                        name = trimmed.substring(5).trim();
                    } else if (trimmed.startsWith("description:")) {
                        description = trimmed.substring(12).trim();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return new Skill(name, description, file);
    }
}
