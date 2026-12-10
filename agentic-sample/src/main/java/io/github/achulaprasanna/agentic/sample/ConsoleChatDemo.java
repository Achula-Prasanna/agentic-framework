package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Console chat against LM Studio (OpenAI-compatible). Configure with env vars:
 * {@code LMSTUDIO_BASE_URL} (default http://localhost:1234/v1) and {@code LMSTUDIO_MODEL}.
 * Commands: {@code /new} starts a new conversation, {@code /quit} exits.
 */
public final class ConsoleChatDemo {

    private ConsoleChatDemo() {}

    public static void main(String[] args) throws Exception {
        try (var ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class)) {
            AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
            AgenticSystem system = ctx.getBean(AgenticSystem.class);
            System.out.println("Supervisor '" + system.definition().id() + "' with sub-agents "
                    + system.registeredSubAgentNames());
            System.out.println("Type a message (/new = new conversation, /quit = exit).");

            String conversationId = UUID.randomUUID().toString();
            var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            while (true) {
                System.out.print("\nyou> ");
                String line = in.readLine();
                if (line == null || line.strip().equals("/quit")) {
                    break;
                }
                if (line.strip().equals("/new")) {
                    conversationId = UUID.randomUUID().toString();
                    System.out.println("(new conversation)");
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                try {
                    AssistantReply reply = assistant.chat(conversationId, line);
                    System.out.println("assistant> " + reply.answer());
                    System.out.println("  [agents invoked: "
                            + (reply.invokedAgents().isEmpty() ? "none" : String.join(", ", reply.invokedAgents()))
                            + "]");
                } catch (RuntimeException e) {
                    System.out.println("error> " + e.getMessage());
                }
            }
        }
    }
}
