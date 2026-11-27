package com.pi.coding.tools;

import com.pi.agent.model.AgentToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodingToolsTest {

    @TempDir
    Path tempDir;

    @Test
    void writeReadAndMultiEditWithDiff() throws Exception {
        WriteTool write = new WriteTool(tempDir);
        ReadTool read = new ReadTool(tempDir);
        EditTool edit = new EditTool(tempDir);

        AgentToolResult writeRes = write.execute("1", Map.of(
                "path", "src/App.java",
                "content", "class App {\n    int a = 1;\n    int b = 2;\n}\n"
        ), null, null);
        assertFalse(writeRes.isError());

        AgentToolResult readRes = read.execute("2", Map.of(
                "path", "src/App.java",
                "offset", 2,
                "limit", 2
        ), null, null);
        assertFalse(readRes.isError());
        assertTrue(readRes.content().get(0).toString().contains("int a = 1;"));

        AgentToolResult editRes = edit.execute("3", Map.of(
                "path", "src/App.java",
                "edits", List.of(
                        Map.of("oldText", "int a = 1;", "newText", "int a = 10;"),
                        Map.of("oldText", "int b = 2;", "newText", "int b = 20;")
                )
        ), null, null);
        assertFalse(editRes.isError());
        String updated = Files.readString(tempDir.resolve("src/App.java"));
        assertTrue(updated.contains("int a = 10;"));
        assertTrue(updated.contains("int b = 20;"));
        assertTrue(((Map<?, ?>) editRes.details()).get("diff").toString().contains("+     int a = 10;"));
    }

    @Test
    void editRejectsAmbiguousMatchesAndOverlappingEdits() throws Exception {
        Path file = tempDir.resolve("dup.txt");
        Files.writeString(file, "foo\nbar\nfoo\n");

        EditTool edit = new EditTool(tempDir);
        AgentToolResult ambiguous = edit.execute("1", Map.of(
                "path", "dup.txt",
                "edits", List.of(Map.of("oldText", "foo", "newText", "baz"))
        ), null, null);
        assertTrue(ambiguous.isError());

        AgentToolResult overlap = edit.execute("2", Map.of(
                "path", "dup.txt",
                "edits", List.of(
                        Map.of("oldText", "foo\nbar", "newText", "x"),
                        Map.of("oldText", "bar\nfoo", "newText", "y")
                )
        ), null, null);
        assertTrue(overlap.isError());
    }

    @Test
    void bashExecutesCommandInCwdAndTailTruncatesLargeOutput() throws Exception {
        BashTool bash = new BashTool(tempDir);
        AgentToolResult ok = bash.execute("1", Map.of("command", "echo hello_pi"), null, null);
        assertFalse(ok.isError());
        assertTrue(ok.content().get(0).toString().contains("hello_pi"));

        StringBuilder big = new StringBuilder();
        for (int i = 1; i <= 2500; i++) {
            big.append("line-").append(i).append('\n');
        }
        Truncate.TruncationResult trunc = Truncate.truncateTail(big.toString(), 2000, 50 * 1024);
        assertTrue(trunc.truncated());
        assertEquals(2000, trunc.outputLines());
        assertTrue(trunc.content().contains("line-2500"));
        assertFalse(trunc.content().contains("line-1\n"));
    }
}
