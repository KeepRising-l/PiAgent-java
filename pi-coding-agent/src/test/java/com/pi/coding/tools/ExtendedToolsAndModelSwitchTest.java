package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Model;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.ai.util.PiJson;
import com.pi.coding.core.PiConfig;
import com.pi.coding.modes.WebServer;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.SessionEntry;
import com.pi.coding.session.SessionManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtendedToolsAndModelSwitchTest {

    @TempDir
    Path tempDir;

    @Test
    void globToolFindsFilesAndSkipsIgnoredDirectories() throws Exception {
        Files.createDirectories(tempDir.resolve("src/main"));
        Files.createDirectories(tempDir.resolve("target/classes"));
        Files.createDirectories(tempDir.resolve("node_modules/pkg"));
        Files.writeString(tempDir.resolve("src/main/App.java"), "class App {}");
        Files.writeString(tempDir.resolve("target/classes/App.java"), "ignored");
        Files.writeString(tempDir.resolve("node_modules/pkg/Index.java"), "ignored");

        GlobTool glob = new GlobTool(tempDir);
        AgentToolResult res = glob.execute("1", Map.of("pattern", "**/*.java"), null, null);
        assertFalse(res.isError());
        String text = textOf(res);
        assertTrue(text.contains("src/main/App.java"));
        assertFalse(text.contains("target/"));
        assertFalse(text.contains("node_modules/"));
    }

    @Test
    void grepToolMatchesRegexWithContextAndSkipsBinaries() throws Exception {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Demo.java"), "line1\npublic void helloWorld() {}\nline3\n");
        Files.writeString(tempDir.resolve("src/notes.txt"), "helloWorld in txt");
        Files.write(tempDir.resolve("src/bin.dat"), new byte[]{0, 1, 2, 'h', 'e', 'l', 'l', 'o'});

        GrepTool grep = new GrepTool(tempDir);
        AgentToolResult res = grep.execute("1", Map.of(
                "pattern", "hello\\w+",
                "glob", "*.java",
                "contextLines", 1
        ), null, null);
        assertFalse(res.isError());
        String text = textOf(res);
        assertTrue(text.contains("src/Demo.java:2: public void helloWorld() {}"));
        assertTrue(text.contains("src/Demo.java:1- line1"));
        assertFalse(text.contains("notes.txt"));
        assertFalse(text.contains("bin.dat"));
    }

    @Test
    void webFetchEnforcesSsrfProtectionAndCleansHtml() throws Exception {
        WebFetchTool guarded = new WebFetchTool();
        for (String blocked : List.of(
                "http://127.0.0.1:8080/secret",
                "http://localhost/admin",
                "http://169.254.169.254/latest/meta-data/",
                "http://10.0.0.1/internal",
                "http://192.168.1.1/router",
                "file:///etc/passwd"
        )) {
            AgentToolResult res = guarded.execute("1", Map.of("url", blocked), null, null);
            assertTrue(res.isError(), "Expected SSRF block for " + blocked);
            assertTrue(textOf(res).contains("SSRF blocked"));
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/doc", exchange -> {
            String html = "<!doctype html><html><head><title>Pi Docs</title>"
                    + "<style>body{color:red}</style><script>alert(1)</script></head>"
                    + "<body><h1>Architecture</h1><p>Read <a href=\"https://example.com\">guide</a>.</p>"
                    + "<ul><li>Loop</li><li>Tools</li></ul></body></html>";
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            WebFetchTool testFetch = new WebFetchTool(HttpClient.newHttpClient(), false);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/doc";
            AgentToolResult ok = testFetch.execute("2", Map.of("url", url), null, null);
            assertFalse(ok.isError());
            String text = textOf(ok);
            assertTrue(text.contains("Title: Pi Docs"));
            assertTrue(text.contains("# Architecture"));
            assertTrue(text.contains("[guide](https://example.com)"));
            assertTrue(text.contains("- Loop"));
            assertFalse(text.contains("alert(1)"));
            assertFalse(text.contains("color:red"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void webSearchSkipsMountingWhenUnconfiguredAndFormatsHitsWhenConfigured() throws Exception {
        List<AgentTool> defaultTools = CodingTools.createCodingTools(tempDir, null, null, null, null);
        assertFalse(defaultTools.stream().anyMatch(t -> "web_search".equals(t.name())),
                "web_search must not be mounted when no backend is configured");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/search", exchange -> {
            String json = "{\"results\":[{\"title\":\"Java 17 Records\",\"url\":\"https://docs.oracle.com/records\",\"content\":\"Concise data carriers.\"}]}";
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/search";
            WebSearchTool search = new WebSearchTool(
                    new WebSearchTool.SearchConfig(WebSearchTool.Backend.SEARXNG, null, endpoint)
            );
            AgentToolResult res = search.execute("1", Map.of("query", "java 17 records"), null, null);
            assertFalse(res.isError());
            String text = textOf(res);
            assertTrue(text.contains("Java 17 Records"));
            assertTrue(text.contains("https://docs.oracle.com/records"));
            assertTrue(text.contains("Concise data carriers."));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void todoWriteAndAskUserToolsOperateProperly() throws Exception {
        TodoWriteTool.TodoStore store = new TodoWriteTool.TodoStore();
        TodoWriteTool todoTool = new TodoWriteTool(store);

        AgentToolResult res = todoTool.execute("1", Map.of("todos", List.of(
                Map.of("id", "1", "content", "Inspect code", "status", "completed"),
                Map.of("id", "2", "content", "Run tests", "status", "in_progress")
        )), null, null);
        assertFalse(res.isError());
        assertEquals(2, store.items().size());
        assertEquals("completed", store.items().get(0).status());

        AskUserTool headlessAsk = new AskUserTool();
        AgentToolResult noHandler = headlessAsk.execute("2", Map.of("question", "Continue?"), null, null);
        assertTrue(noHandler.isError());

        AskUserTool interactiveAsk = new AskUserTool((id, q, opts, sig) -> opts.get(0));
        AgentToolResult answered = interactiveAsk.execute("3", Map.of(
                "question", "Choose DB",
                "options", List.of("PostgreSQL", "SQLite")
        ), null, null);
        assertFalse(answered.isError());
        assertTrue(textOf(answered).contains("PostgreSQL"));
    }

    @Test
    void modelSwitchingPersistsEntryAndWorksOverWebApi() throws Exception {
        Model initial = Model.openAiCompatible("gpt-4o-mini", "openai", "http://127.0.0.1:1/v1");
        SessionManager sm = SessionManager.inMemory(tempDir);
        AgentSession session = new AgentSession(
                tempDir, initial, new FauxStreamFunction(), null, sm, List.of(), List.of(), null
        );

        session.switchModel("workbuddy-ai/deepseek-v4.1-flash-sg");
        assertEquals("workbuddy-ai/deepseek-v4.1-flash-sg", session.model().id());
        assertTrue(sm.allEntries().stream().anyMatch(e -> e instanceof SessionEntry.ModelChangeEntry mc
                && "workbuddy-ai/deepseek-v4.1-flash-sg".equals(mc.modelId())));

        PiConfig cfgStore = new PiConfig(tempDir.resolve("config.json"));
        session.setConfigStore(cfgStore);

        WebServer server = new WebServer(session, tempDir, null, null, null, 0);
        int port = server.start();
        HttpClient http = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        try {
            HttpResponse<String> switchResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/model"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"model\":\"claude-sonnet-4-5\",\"baseUrl\":\"http://127.0.0.1:3425/v1\",\"apiKey\":\"sk-test-secret\",\"tavilyApiKey\":\"tvly-test-key\"}"
                            ))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, switchResp.statusCode());
            assertEquals("claude-sonnet-4-5", session.model().id());
            assertEquals("http://127.0.0.1:3425/v1", session.model().baseUrl());
            assertTrue(session.hasApiKey());
            assertTrue(session.hasWebSearch());
            assertFalse(switchResp.body().contains("sk-test-secret"), "Raw API key must never be echoed in response");
            assertFalse(switchResp.body().contains("tvly-test-key"), "Raw Tavily key must never be echoed in response");

            // Verify config was persisted to local PiConfig file
            PiConfig.Data reloaded = cfgStore.load();
            assertEquals("claude-sonnet-4-5", reloaded.model());
            assertEquals("http://127.0.0.1:3425/v1", reloaded.baseUrl());
            assertEquals("sk-test-secret", reloaded.apiKey());
            assertEquals("tvly-test-key", reloaded.tavilyApiKey());

            HttpResponse<String> stateResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/state")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, stateResp.statusCode());
            assertTrue(stateResp.body().contains("\"hasApiKey\":true"));
            assertTrue(stateResp.body().contains("\"webSearchEnabled\":true"));
            assertFalse(stateResp.body().contains("sk-test-secret"));

            HttpResponse<String> listResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/models")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, listResp.statusCode());
            Map<String, Object> body = PiJson.parseObject(listResp.body());
            assertEquals("claude-sonnet-4-5", body.get("current"));
        } finally {
            server.stop();
        }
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
}
