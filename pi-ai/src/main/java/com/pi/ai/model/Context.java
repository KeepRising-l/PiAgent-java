package com.pi.ai.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Raw context input and normalized TranscriptContext passed to providers.
 * Mirrors Pi's Context vs TranscriptContext separation where system prompt
 * and tool declarations are carried in the transcript's leading SystemMessage.
 */
public record Context(
        String systemPrompt,
        List<Message> messages,
        List<ToolDefinition> tools
) {
    public TranscriptContext normalize() {
        List<Message> normalized = new ArrayList<>();
        boolean hasLeadingSystem = !messages.isEmpty() && messages.get(0) instanceof Message.SystemMessage;
        if (!hasLeadingSystem && ((systemPrompt != null && !systemPrompt.isBlank()) || (tools != null && !tools.isEmpty()))) {
            normalized.add(Message.SystemMessage.of(systemPrompt == null ? "" : systemPrompt, tools));
        }
        normalized.addAll(messages);
        return new TranscriptContext(List.copyOf(normalized));
    }

    public record TranscriptContext(List<Message> messages) {
        /**
         * Replays system messages in order to derive the active system prompt text
         * and active tool declarations for providers that pass them separately.
         */
        public ResolvedTranscript resolve() {
            StringBuilder prompt = new StringBuilder();
            List<ToolDefinition> activeTools = new ArrayList<>();
            List<Message> conversational = new ArrayList<>();
            for (Message msg : messages) {
                if (msg instanceof Message.SystemMessage sys) {
                    if (sys.content() != null && !sys.content().isBlank()) {
                        if (!prompt.isEmpty()) {
                            prompt.append("\n\n");
                        }
                        prompt.append(sys.content());
                    }
                    if (sys.toolsAdded() != null) {
                        for (ToolDefinition tool : sys.toolsAdded()) {
                            activeTools.removeIf(t -> t.name().equals(tool.name()));
                            activeTools.add(tool);
                        }
                    }
                    if (sys.toolsRemoved() != null) {
                        for (String removed : sys.toolsRemoved()) {
                            activeTools.removeIf(t -> t.name().equals(removed));
                        }
                    }
                } else {
                    conversational.add(msg);
                }
            }
            return new ResolvedTranscript(prompt.toString(), List.copyOf(activeTools), List.copyOf(conversational));
        }
    }

    public record ResolvedTranscript(
            String systemPrompt,
            List<ToolDefinition> tools,
            List<Message> conversationalMessages
    ) {
    }
}
