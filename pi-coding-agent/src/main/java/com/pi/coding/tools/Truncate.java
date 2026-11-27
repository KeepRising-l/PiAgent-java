package com.pi.coding.tools;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic head/tail truncation utilities protecting the LLM context window
 * from oversized file reads or command outputs (mirrors Pi's truncate.ts).
 */
public final class Truncate {

    public static final int DEFAULT_MAX_LINES = 2000;
    public static final int DEFAULT_MAX_BYTES = 50 * 1024;

    private Truncate() {
    }

    public record TruncationResult(
            String content,
            boolean truncated,
            String truncatedBy,
            int totalLines,
            int outputLines,
            int totalBytes,
            int outputBytes
    ) {
    }

    public static TruncationResult truncateHead(String text, int maxLines, int maxBytes) {
        if (text == null || text.isEmpty()) {
            return new TruncationResult("", false, null, 0, 0, 0, 0);
        }
        byte[] allBytes = text.getBytes(StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        int totalLines = lines.length;
        int totalBytes = allBytes.length;

        if (totalLines <= maxLines && totalBytes <= maxBytes) {
            return new TruncationResult(text, false, null, totalLines, totalLines, totalBytes, totalBytes);
        }

        List<String> kept = new ArrayList<>();
        int bytesUsed = 0;
        String truncatedBy = "lines";

        for (int i = 0; i < lines.length; i++) {
            if (i >= maxLines) {
                truncatedBy = "lines";
                break;
            }
            String line = lines[i];
            int lineBytes = line.getBytes(StandardCharsets.UTF_8).length + (i > 0 ? 1 : 0);
            if (bytesUsed + lineBytes > maxBytes) {
                truncatedBy = "bytes";
                break;
            }
            kept.add(line);
            bytesUsed += lineBytes;
        }

        String out = String.join("\n", kept);
        return new TruncationResult(
                out,
                true,
                truncatedBy,
                totalLines,
                kept.size(),
                totalBytes,
                out.getBytes(StandardCharsets.UTF_8).length
        );
    }

    public static TruncationResult truncateTail(String text, int maxLines, int maxBytes) {
        if (text == null || text.isEmpty()) {
            return new TruncationResult("", false, null, 0, 0, 0, 0);
        }
        byte[] allBytes = text.getBytes(StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        int totalLines = lines.length;
        int totalBytes = allBytes.length;

        if (totalLines <= maxLines && totalBytes <= maxBytes) {
            return new TruncationResult(text, false, null, totalLines, totalLines, totalBytes, totalBytes);
        }

        List<String> keptReverse = new ArrayList<>();
        int bytesUsed = 0;
        String truncatedBy = "lines";

        for (int i = lines.length - 1; i >= 0; i--) {
            if (keptReverse.size() >= maxLines) {
                truncatedBy = "lines";
                break;
            }
            String line = lines[i];
            int lineBytes = line.getBytes(StandardCharsets.UTF_8).length + (keptReverse.isEmpty() ? 0 : 1);
            if (bytesUsed + lineBytes > maxBytes) {
                truncatedBy = "bytes";
                break;
            }
            keptReverse.add(line);
            bytesUsed += lineBytes;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = keptReverse.size() - 1; i >= 0; i--) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(keptReverse.get(i));
        }
        String out = sb.toString();
        return new TruncationResult(
                out,
                true,
                truncatedBy,
                totalLines,
                keptReverse.size(),
                totalBytes,
                out.getBytes(StandardCharsets.UTF_8).length
        );
    }

    public static String formatSize(int bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format("%.1fKB", bytes / 1024.0);
        return String.format("%.1fMB", bytes / (1024.0 * 1024.0));
    }
}
