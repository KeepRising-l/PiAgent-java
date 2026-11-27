package com.pi.coding.session;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void jsonlAppendOnlyTreeSupportsBranchingAndReload() throws Exception {
        SessionManager mgr = SessionManager.create(tempDir, tempDir.resolve("sessions"));
        String u1 = mgr.appendMessage(Message.UserMessage.text("hello"));
        String a1 = mgr.appendMessage(assistant("hi there"));
        mgr.appendMessage(Message.UserMessage.text("branch A"));

        assertEquals(3, mgr.getBranch().size());

        // Branch from a1 without deleting branch A
        mgr.branch(a1);
        mgr.appendMessage(Message.UserMessage.text("branch B"));

        assertEquals(3, mgr.getBranch().size());
        assertEquals(4, mgr.allEntries().size());

        // Reopen from JSONL file on disk
        SessionManager reopened = SessionManager.open(mgr.sessionFile(), tempDir);
        assertEquals(4, reopened.allEntries().size());
        List<SessionEntry> branch = reopened.getBranch();
        assertEquals(3, branch.size());
        assertEquals(u1, branch.get(0).id());
        String lastText = ((Message.UserMessage) ((SessionEntry.MessageEntry) branch.get(2)).message()).textContent();
        assertEquals("branch B", lastText);
    }

    @Test
    void nonDestructiveCompactionSummarizesOlderMessagesWhileKeepingRawEntries() throws Exception {
        SessionManager mgr = SessionManager.create(tempDir, tempDir.resolve("sessions"));
        for (int i = 1; i <= 6; i++) {
            mgr.appendMessage(Message.UserMessage.text("question " + i));
            mgr.appendMessage(assistant("answer " + i));
        }

        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction().enqueueResponse(assistant("Compacted goals & facts"));

        Compaction.CompactionResult result = Compaction.compact(mgr, model, faux, null, 4);
        assertTrue(result.compacted());
        // Raw 12 messages + 1 compaction entry all remain on disk
        assertEquals(13, mgr.allEntries().size());
        assertTrue(Files.readAllLines(mgr.sessionFile()).size() >= 14);

        SessionManager.SessionContext rebuilt = mgr.buildSessionContext();
        // 1 summary user message + 4 kept recent messages = 5
        assertEquals(5, rebuilt.messages().size());
    }

    private static Message.AssistantMessage assistant(String text) {
        return new Message.AssistantMessage(
                List.of(new ContentBlock.TextContent(text)),
                "openai-completions", "mock", "mock",
                Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
        );
    }
}
