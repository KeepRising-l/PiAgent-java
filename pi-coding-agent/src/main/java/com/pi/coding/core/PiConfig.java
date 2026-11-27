package com.pi.coding.core;

import com.pi.ai.util.PiJson;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Local user configuration persisted outside git workspaces (default: ~/.pi/config.json).
 * Stores baseUrl, apiKey, model, provider, and tavilyApiKey so Web UI / CLI settings survive restarts.
 */
public final class PiConfig {

    public record Data(
            String provider,
            String baseUrl,
            String apiKey,
            String model,
            String tavilyApiKey
    ) {
        public static Data empty() {
            return new Data(null, null, null, null, null);
        }

        public Data mergedWith(String provider, String baseUrl, String apiKey, String model, String tavilyApiKey) {
            return new Data(
                    nonBlankOr(provider, this.provider),
                    nonBlankOr(baseUrl, this.baseUrl),
                    nonBlankOr(apiKey, this.apiKey),
                    nonBlankOr(model, this.model),
                    nonBlankOr(tavilyApiKey, this.tavilyApiKey)
            );
        }

        private static String nonBlankOr(String candidate, String fallback) {
            return (candidate != null && !candidate.isBlank()) ? candidate.trim() : fallback;
        }
    }

    private final Path filePath;

    public PiConfig(Path filePath) {
        this.filePath = filePath.toAbsolutePath().normalize();
    }

    public static Path defaultPath() {
        String override = System.getenv("PI_CONFIG_FILE");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim()).toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty("user.home"), ".pi", "config.json").toAbsolutePath().normalize();
    }

    public Path filePath() {
        return filePath;
    }

    public synchronized Data load() {
        if (!Files.isRegularFile(filePath)) {
            return Data.empty();
        }
        try {
            String raw = Files.readString(filePath, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                return Data.empty();
            }
            Map<String, Object> m = PiJson.parseObject(raw);
            return new Data(
                    str(m.get("provider")),
                    str(m.get("baseUrl")),
                    str(m.get("apiKey")),
                    str(m.get("model")),
                    str(m.get("tavilyApiKey"))
            );
        } catch (Exception e) {
            return Data.empty();
        }
    }

    public synchronized void save(Data data) {
        try {
            if (filePath.getParent() != null) {
                Files.createDirectories(filePath.getParent());
            }
            Map<String, Object> map = new LinkedHashMap<>();
            if (data.provider() != null && !data.provider().isBlank()) map.put("provider", data.provider());
            if (data.baseUrl() != null && !data.baseUrl().isBlank()) map.put("baseUrl", data.baseUrl());
            if (data.apiKey() != null && !data.apiKey().isBlank()) map.put("apiKey", data.apiKey());
            if (data.model() != null && !data.model().isBlank()) map.put("model", data.model());
            if (data.tavilyApiKey() != null && !data.tavilyApiKey().isBlank()) map.put("tavilyApiKey", data.tavilyApiKey());
            String pretty = PiJson.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(map);
            Files.writeString(filePath, pretty + "\n", StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist config to " + filePath, e);
        }
    }

    private static String str(Object o) {
        if (!(o instanceof String s) || s.isBlank()) {
            return null;
        }
        return s.trim();
    }
}
