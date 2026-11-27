package com.pi.coding.modes;

import com.pi.ai.model.ContentBlock;
import com.pi.ai.model.Message;
import com.pi.ai.model.Model;
import com.pi.ai.model.StopReason;
import com.pi.ai.model.Usage;
import com.pi.ai.provider.FauxStreamFunction;
import com.pi.ai.util.PiJson;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebServerTest {

    @TempDir
    Path tempDir;

    @Test
    void servesStateFilesAndSuspendsHighRiskToolUntilApproved() throws Exception {
        Files.writeString(tempDir.resolve("README.txt"), "hello workspace");
        Model model = Model.openAiCompatible("mock", "mock", "http://localhost");
        FauxStreamFunction faux = new FauxStreamFunction()
                .enqueueResponse(new Message.AssistantMessage(
                        List.of(new ContentBlock.ToolCall("tc1", "write", Map.of("path", "created.txt", "content", "approved!"))),
                        "openai-completions", "mock", "mock",
                        Usage.ZERO, StopReason.TOOL_USE, null, System.currentTimeMillis(), null
                ))
                .enqueueResponse(new Message.AssistantMessage(
                        List.of(new ContentBlock.TextContent("Done writing.")),
                        "openai-completions", "mock", "mock",
                        Usage.ZERO, StopReason.STOP, null, System.currentTimeMillis(), null
                ));

        WebServer.ApprovalGate gate = new WebServer.ApprovalGate();
        AgentSession session = new AgentSession(
                tempDir, model, faux, null, SessionManager.inMemory(tempDir), List.of(gate), List.of(), null
        );
        WebServer server = new WebServer(session, tempDir, null, null, gate, 0);
        int port = server.start();
        HttpClient http = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;

        try {
            // Verify /api/files lists README.txt
            HttpResponse<String> filesResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/files")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, filesResp.statusCode());
            assertTrue(filesResp.body().contains("README.txt"));

            // Trigger prompt that invokes high-risk write tool
            HttpResponse<String> promptResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/prompt"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"create file\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, promptResp.statusCode());

            // Poll /api/state until pending approval appears
            String approvalId = null;
            for (int i = 0; i < 40; i++) {
                HttpResponse<String> stateResp = http.send(
                        HttpRequest.newBuilder(URI.create(base + "/api/state")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                Map<String, Object> state = PiJson.parseObject(stateResp.body());
                if (state.get("pendingApprovals") instanceof List<?> list && !list.isEmpty()
                        && list.get(0) instanceof Map<?, ?> apr) {
                    approvalId = String.valueOf(apr.get("approvalId"));
                    break;
                }
                Thread.sleep(50);
            }
            assertTrue(approvalId != null, "Expected pending approval for write tool");

            // Approve via HTTP endpoint
            HttpResponse<String> approveResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/approvals/" + approvalId))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"approved\":true}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, approveResp.statusCode());

            session.waitForIdle();
            assertEquals("approved!", Files.readString(tempDir.resolve("created.txt")));
        } finally {
            server.stop();
        }
    }
}
