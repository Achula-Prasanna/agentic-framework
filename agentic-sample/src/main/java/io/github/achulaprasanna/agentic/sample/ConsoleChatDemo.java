package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.PageContext;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Locale;
import java.util.UUID;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Console chat against LM Studio (OpenAI-compatible). Configure with env vars:
 * {@code LMSTUDIO_BASE_URL} (default http://localhost:1234/v1) and {@code LMSTUDIO_MODEL}.
 *
 * <p>Phase 2 has no identity resolution, so the demo runs as a fixed test user ({@link #DEMO_USER}), in the JVM's
 * locale and time zone.
 *
 * <p>Commands: {@code /new} starts a new conversation, {@code /page <type> <id>} simulates being on a ABC page
 * (e.g. {@code /page project 30123}), {@code /page} clears it, {@code /reload} reloads the agent files (useful with
 * {@code agentic.definitions.directory}), {@code /quit} exits.
 */
public final class ConsoleChatDemo {

    static final UserContext DEMO_USER =
            new UserContext("demo.user", "Demo User", Locale.getDefault(), ZoneId.systemDefault());

    private ConsoleChatDemo() {}

    public static void main(String[] args) throws Exception {
        try (var ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class)) {
            AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
            AgenticSystem system = assistant.system();
            System.out.println("Supervisor '" + system.definition().id() + "' with sub-agents "
                    + system.registeredSubAgentNames() + " (graph " + system.version() + ")");
            System.out.println("Signed in as " + DEMO_USER.displayName() + " (" + DEMO_USER.userId() + ").");
            System.out.println("Type a message (/new = new conversation, /page <type> <id> = set page, "
                    + "/reload = reload agent files, /quit = exit).");

            RequestContext request = RequestContext.of(UUID.randomUUID().toString(), DEMO_USER);
            var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            while (true) {
                System.out.print("\nyou> ");
                String line = in.readLine();
                if (line == null || line.strip().equals("/quit")) {
                    break;
                }
                String command = line.strip();
                if (command.equals("/new")) {
                    request = RequestContext.of(UUID.randomUUID().toString(), DEMO_USER);
                    System.out.println("(new conversation)");
                    continue;
                }
                if (command.equals("/reload")) {
                    var result = ctx.getBean(AgenticSystemHolder.class).reload();
                    System.out.println("(" + result.outcome() + ", graph " + result.version() + ")");
                    result.problems().forEach(p -> System.out.println("  - " + p));
                    continue;
                }
                if (command.equals("/page") || command.startsWith("/page ")) {
                    request = request.withPage(parsePage(command));
                    System.out.println(request.pageContext()
                            .map(p -> "(on page " + p.entityType() + " " + p.entityId() + ")")
                            .orElse("(no page)"));
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                try {
                    AssistantReply reply = assistant.chat(request, line);
                    System.out.println("assistant> " + reply.answer());
                    System.out.println("  [agents invoked: "
                            + (reply.invokedAgents().isEmpty() ? "none" : String.join(", ", reply.invokedAgents()))
                            + "; graph " + reply.graphVersion() + "]");
                    reply.specialistResults().forEach(r -> System.out.println("  [" + r.agent() + ": "
                            + r.response().status() + (r.response().entities().isEmpty() ? "" : ", entities "
                            + r.response().entities().stream().map(e -> e.type() + " " + e.id()).toList())
                            + "]"));
                } catch (RuntimeException e) {
                    System.out.println("error> " + e.getMessage());
                }
            }
        }
    }

    /** {@code /page} → no page; {@code /page project 30123} → that page. */
    static PageContext parsePage(String command) {
        String[] parts = command.strip().split("\\s+");
        if (parts.length == 1) {
            return null;
        }
        if (parts.length != 3) {
            System.out.println("usage: /page <type> <id>   or   /page   (to clear)");
            return null;
        }
        return new PageContext(parts[1], parts[2]);
    }
}
