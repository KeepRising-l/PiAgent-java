package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.agent.model.ToolExecutionMode;
import com.pi.ai.stream.CancellationToken;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "ask_user" tool: pauses execution and waits for explicit user confirmation or choice
 * via a pluggable UserQuestionHandler (Interactive CLI prompt or Web UI inline question card).
 */
public final class AskUserTool implements AgentTool {

    @FunctionalInterface
    public interface UserQuestionHandler {
        String ask(String toolCallId, String question, List<String> options, CancellationToken signal) throws Exception;
    }

    private volatile UserQuestionHandler handler;

    public AskUserTool() {
    }

    public AskUserTool(UserQuestionHandler handler) {
        this.handler = handler;
    }

    public void setHandler(UserQuestionHandler handler) {
        this.handler = handler;
    }

    @Override
    public String name() {
        return "ask_user";
    }

    @Override
    public String description() {
        return "Pause and ask the user a concise clarification or confirmation question (with optional choices) "
                + "when requirements are ambiguous or an architectural trade-off needs user approval.";
    }

    @Override
    public ToolExecutionMode executionMode() {
        return ToolExecutionMode.SEQUENTIAL;
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("question", Map.of("type", "string", "description", "Clear, concise question for the user"));
        props.put("options", Map.of("type", "array", "items", Map.of("type", "string"),
                "description", "Optional list of suggested choices"));
        return Map.of("type", "object", "properties", props, "required", List.of("question"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String question = args.get("question") == null ? null : String.valueOf(args.get("question")).trim();
        if (question == null || question.isBlank()) {
            return AgentToolResult.error("Missing required parameter: question");
        }
        List<String> options = new ArrayList<>();
        if (args.get("options") instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    options.add(String.valueOf(item).trim());
                }
            }
        }

        UserQuestionHandler activeHandler = this.handler;
        if (activeHandler == null) {
            return AgentToolResult.error(
                    "Interactive ask_user is unavailable in non-interactive mode. "
                            + "Proceed with a sensible default or clearly ask the user in your text response."
            );
        }

        String answer = activeHandler.ask(toolCallId, question, List.copyOf(options), signal);
        if (answer == null || answer.isBlank()) {
            return AgentToolResult.error("User provided no answer or cancelled the question.");
        }
        return AgentToolResult.text(
                "User answered: " + answer.trim(),
                Map.of("question", question, "options", options, "answer", answer.trim())
        );
    }
}
