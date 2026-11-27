package com.pi.coding.memory;

import java.util.Locale;

/**
 * Storage scope for persistent long-term memories.
 */
public enum MemoryScope {
    PROJECT("project"),
    SHARED("shared");

    private final String wireValue;

    MemoryScope(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    /**
     * Parses scope string ("project", "shared", or alias "global").
     * Returns null when raw is null/blank or "all".
     */
    public static MemoryScope parseOptional(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "project" -> PROJECT;
            case "shared", "global" -> SHARED;
            case "all" -> null;
            default -> throw new IllegalArgumentException("Invalid memory scope: " + raw + " (expected: project, shared)");
        };
    }
}
