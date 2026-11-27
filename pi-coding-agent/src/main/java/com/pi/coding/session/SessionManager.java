package com.pi.coding.session;

import com.pi.agent.model.AgentMessage;
import com.pi.ai.model.Message;
import com.pi.ai.util.PiJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only tree-structured JSONL SessionManager mirroring Pi's session-manager.ts:
 * - Never overwrites past entries on disk; each append writes a single JSON line
 * - Supports branching/forking from any historical entry id via leafId
 * - Reconstructs active LLM context from the active branch + latest CompactionEntry
 */
public final class SessionManager {

    public record SessionContext(
            List<AgentMessage> messages,
            String thinkingLevel,
            String provider,
            String modelId
    ) {
    }

    private final Path cwd;
    private final Path sessionFile;
    private final boolean persist;
    private SessionEntry.SessionHeader header;
    private final List<SessionEntry> entries = new ArrayList<>();
    private final Map<String, SessionEntry> byId = new LinkedHashMap<>();
    private String leafId;
    private boolean headerPersisted = false;

    private SessionManager(Path cwd, Path sessionFile, boolean persist) {
        this.cwd = cwd.toAbsolutePath().normalize();
        this.sessionFile = sessionFile;
        this.persist = persist;
        this.header = new SessionEntry.SessionHeader(
                SessionEntry.CURRENT_VERSION,
                UUID.randomUUID().toString(),
                Instant.now().toString(),
                this.cwd.toString(),
                null
        );
    }

    public static SessionManager inMemory(Path cwd) {
        return new SessionManager(cwd, null, false);
    }

    public static SessionManager create(Path cwd, Path sessionDir) {
        String fileName = Instant.now().toString().replace(":", "-") + "_" + UUID.randomUUID().toString().substring(0, 8) + ".jsonl";
        Path file = sessionDir.toAbsolutePath().normalize().resolve(fileName);
        return new SessionManager(cwd, file, true);
    }

    public static SessionManager open(Path sessionFile, Path fallbackCwd) throws IOException {
        SessionManager mgr = new SessionManager(fallbackCwd, sessionFile.toAbsolutePath().normalize(), true);
        if (!Files.exists(sessionFile)) {
            return mgr;
        }
        List<String> lines = Files.readAllLines(sessionFile, StandardCharsets.UTF_8);
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            SessionEntry entry = PiJson.mapper().readValue(line, SessionEntry.class);
            if (entry instanceof SessionEntry.SessionHeader h) {
                mgr.header = h;
                mgr.headerPersisted = true;
            } else {
                mgr.entries.add(entry);
                mgr.byId.put(entry.id(), entry);
                mgr.leafId = entry.id();
            }
        }
        return mgr;
    }

    public synchronized String sessionId() {
        return header.id();
    }

    public synchronized Path sessionFile() {
        return sessionFile;
    }

    public synchronized String leafId() {
        return leafId;
    }

    public synchronized List<SessionEntry> allEntries() {
        return List.copyOf(entries);
    }

    public synchronized SessionEntry getEntry(String entryId) {
        return entryId == null ? null : byId.get(entryId);
    }

    public synchronized String parentIdOf(String entryId) {
        SessionEntry entry = entryId == null ? null : byId.get(entryId);
        return entry == null ? null : parentIdOf(entry);
    }

    public synchronized String appendMessage(Message message) {
        String id = newEntryId();
        SessionEntry.MessageEntry entry = new SessionEntry.MessageEntry(
                id, leafId, Instant.now().toString(), message
        );
        appendEntry(entry);
        return id;
    }

    public synchronized String appendModelChange(String provider, String modelId) {
        String id = newEntryId();
        SessionEntry.ModelChangeEntry entry = new SessionEntry.ModelChangeEntry(
                id, leafId, Instant.now().toString(), provider, modelId
        );
        appendEntry(entry);
        return id;
    }

    public synchronized String appendThinkingLevelChange(String thinkingLevel) {
        String id = newEntryId();
        SessionEntry.ThinkingLevelChangeEntry entry = new SessionEntry.ThinkingLevelChangeEntry(
                id, leafId, Instant.now().toString(), thinkingLevel
        );
        appendEntry(entry);
        return id;
    }

    public synchronized String appendCompaction(String summary, String firstKeptEntryId, long tokensBefore) {
        String id = newEntryId();
        SessionEntry.CompactionEntry entry = new SessionEntry.CompactionEntry(
                id, leafId, Instant.now().toString(), summary, firstKeptEntryId, tokensBefore
        );
        appendEntry(entry);
        return id;
    }

    /**
     * Moves leafId to an earlier entry in the tree so subsequent appends create a new branch
     * without mutating or deleting the existing branch.
     */
    public synchronized void branch(String entryId) {
        if (entryId == null) {
            this.leafId = null;
            return;
        }
        if (!byId.containsKey(entryId)) {
            throw new IllegalArgumentException("Entry not found: " + entryId);
        }
        this.leafId = entryId;
    }

    public synchronized List<SessionEntry> getBranch() {
        return getBranch(leafId);
    }

    public synchronized List<SessionEntry> getBranch(String fromId) {
        List<SessionEntry> path = new ArrayList<>();
        String currentId = fromId;
        while (currentId != null) {
            SessionEntry entry = byId.get(currentId);
            if (entry == null) {
                break;
            }
            path.add(entry);
            currentId = parentIdOf(entry);
        }
        Collections.reverse(path);
        return path;
    }

    /**
     * Reconstructs the active model context along the current branch,
     * applying the latest CompactionEntry if present while preserving all raw entries on disk.
     */
    public synchronized SessionContext buildSessionContext() {
        List<SessionEntry> branch = getBranch();
        String thinking = "off";
        String provider = null;
        String modelId = null;
        SessionEntry.CompactionEntry latestCompaction = null;
        int compactionIndex = -1;

        for (int i = 0; i < branch.size(); i++) {
            SessionEntry e = branch.get(i);
            if (e instanceof SessionEntry.ThinkingLevelChangeEntry tc) {
                thinking = tc.thinkingLevel();
            } else if (e instanceof SessionEntry.ModelChangeEntry mc) {
                provider = mc.provider();
                modelId = mc.modelId();
            } else if (e instanceof SessionEntry.CompactionEntry ce) {
                latestCompaction = ce;
                compactionIndex = i;
            }
        }

        List<AgentMessage> messages = new ArrayList<>();
        if (latestCompaction != null) {
            messages.add(AgentMessage.of(Message.UserMessage.text(
                    "[Compaction Summary]\n" + latestCompaction.summary()
            )));
            boolean keeping = false;
            for (int i = 0; i < branch.size(); i++) {
                SessionEntry e = branch.get(i);
                if (e.id().equals(latestCompaction.firstKeptEntryId())) {
                    keeping = true;
                }
                if (keeping && i < compactionIndex && e instanceof SessionEntry.MessageEntry me) {
                    messages.add(me.toAgentMessage());
                }
            }
            for (int i = compactionIndex + 1; i < branch.size(); i++) {
                if (branch.get(i) instanceof SessionEntry.MessageEntry me) {
                    messages.add(me.toAgentMessage());
                }
            }
        } else {
            for (SessionEntry e : branch) {
                if (e instanceof SessionEntry.MessageEntry me) {
                    messages.add(me.toAgentMessage());
                }
            }
        }

        return new SessionContext(messages, thinking, provider, modelId);
    }

    private void appendEntry(SessionEntry entry) {
        entries.add(entry);
        byId.put(entry.id(), entry);
        leafId = entry.id();
        if (persist && sessionFile != null) {
            persistEntry(entry);
        }
    }

    private void persistEntry(SessionEntry entry) {
        try {
            if (sessionFile.getParent() != null) {
                Files.createDirectories(sessionFile.getParent());
            }
            StringBuilder sb = new StringBuilder();
            if (!headerPersisted) {
                sb.append(PiJson.stringify(header)).append('\n');
                headerPersisted = true;
            }
            sb.append(PiJson.stringify(entry)).append('\n');
            Files.writeString(
                    sessionFile,
                    sb.toString(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            throw new IllegalStateException("Failed to append session entry to " + sessionFile, e);
        }
    }

    private String newEntryId() {
        String id;
        do {
            id = UUID.randomUUID().toString().substring(0, 8);
        } while (byId.containsKey(id));
        return id;
    }

    private static String parentIdOf(SessionEntry entry) {
        if (entry instanceof SessionEntry.MessageEntry e) return e.parentId();
        if (entry instanceof SessionEntry.ModelChangeEntry e) return e.parentId();
        if (entry instanceof SessionEntry.ThinkingLevelChangeEntry e) return e.parentId();
        if (entry instanceof SessionEntry.CompactionEntry e) return e.parentId();
        if (entry instanceof SessionEntry.BranchSummaryEntry e) return e.parentId();
        return null;
    }
}
