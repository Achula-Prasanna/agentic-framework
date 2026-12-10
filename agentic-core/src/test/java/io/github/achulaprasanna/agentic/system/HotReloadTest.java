package io.github.achulaprasanna.agentic.system;

import static io.github.achulaprasanna.agentic.support.TestUsers.request;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder.ReloadResult.Outcome;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

/** Definitions from a folder on disk over the classpath, and hot reload (Phase 2 step 8). */
class HotReloadTest {

    static final CountDownLatch BLOCKER_ENTERED = new CountDownLatch(1);
    static final CountDownLatch BLOCKER_RELEASE = new CountDownLatch(1);

    @Configuration
    static class BlockerConfig {
        /** A custom agent that waits, to hold a request in flight while the graph is swapped. */
        @Bean
        CustomAgent blockingAgent() {
            return (task, scope) -> {
                BLOCKER_ENTERED.countDown();
                try {
                    BLOCKER_RELEASE.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "unblocked";
            };
        }
    }

    @TempDir
    Path dir;

    private AnnotationConfigApplicationContext ctx;

    @AfterEach
    void close() {
        if (ctx != null) {
            ctx.close();
        }
    }

    private void start(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.skills.location", "classpath:/test-skills/",
                "agentic.limits.timeout", "10s",
                "agentic.definitions.directory", dir.toString(),
                "agentic.reload.enabled", "false"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(AgenticSystemTest.TestConfig.class, BlockerConfig.class);
        ctx.refresh();
    }

    private void write(String relative, String content) throws IOException {
        Path file = dir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private AgenticSystemHolder holder() {
        return ctx.getBean(AgenticSystemHolder.class);
    }

    private ScriptedChatModel model(String profile) {
        return ctx.getBean(ScriptedModelProvider.class).model(profile);
    }

    private static AgentDefinition agent(AgenticSystem system, String id) {
        return system.subAgents().stream().filter(d -> id.equals(d.id())).findFirst().orElseThrow();
    }

    private static String specialist(String id, String prompt) {
        return """
                ---
                id: %s
                type: specialist
                description: Answers %s questions.
                model: fast
                version: 2
                ---
                %s
                """.formatted(id, id, prompt);
    }

    @Test
    void filesOnDiskOverrideTheClasspathByIdAndByName() throws IOException {
        write("agents/alpha.md", specialist("alpha", "Alpha from disk. {{include: shared-rules}}"));
        write("prompts/shared-rules.md", "Rules from disk.");
        write("skills/alpha-rules/SKILL.md", """
                ---
                name: alpha-rules
                description: Alpha rules, edited on disk.
                ---
                DISK ALPHA BODY
                """);

        start(Map.of());
        AgenticSystem system = holder().current();

        AgentDefinition alpha = agent(system, "alpha");
        assertThat(alpha.origin()).isEqualTo(dir.resolve("agents/alpha.md").toString());
        assertThat(alpha.version()).isEqualTo("2");
        assertThat(alpha.contentHash()).hasSize(12);
        // the fragment on disk wins, also for the classpath supervisor that includes it
        assertThat(alpha.systemPrompt()).startsWith("Alpha from disk. Rules from disk.");
        assertThat(system.definition().systemPrompt()).startsWith("Route to the right agent. Rules from disk.");
        assertThat(agent(system, "beta").origin()).isEqualTo("classpath:/test-agents/beta.json");
        assertThat(system.skills().skill("alpha-rules").orElseThrow().content()).contains("DISK ALPHA BODY");
        assertThat(system.version()).matches("1-[0-9a-f]{8}");
    }

    @Test
    void aReloadSwapsTheGraphAndConversationsContinue() throws IOException {
        start(Map.of());
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        String v1 = holder().current().version();
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "Hello."}}""");
        AssistantReply first = assistant.chat(request("c1"), "My project is Apollo");
        assertThat(first.graphVersion()).isEqualTo(v1);

        write("agents/zeta.md", specialist("zeta", "Zeta specialist."));
        var result = holder().reload();

        assertThat(result.outcome()).isEqualTo(Outcome.SWAPPED);
        assertThat(result.version()).startsWith("2-").isNotEqualTo(v1);
        assertThat(holder().current().registeredSubAgentNames()).contains("zeta");
        model("default").plan("""
                {"agentName": "zeta", "arguments": {"task": "about Apollo"}}""", """
                {"agentName": "done", "arguments": {"response": "ok"}}""");
        AssistantReply second = assistant.chat(request("c1"), "What about it?");

        assertThat(second.graphVersion()).isEqualTo(result.version());
        assertThat(second.invokedAgents()).containsExactly("zeta");
        // the new graph's planner still sees turn 1: transcript, summary and entities live outside the graph
        List<ChatRequest> planner = model("default").requests();
        assertThat(((SystemMessage) planner.get(1).messages().get(0)).text()).contains("User: My project is Apollo");
        assertThat(assistant.transcript().turns("c1")).hasSize(2);
    }

    @Test
    void aBrokenEditKeepsTheLastGoodGraphAndNamesTheFile() throws IOException {
        start(Map.of());
        String good = holder().current().version();
        write("agents/broken.md", """
                ---
                id: broken
                type: specialist
                description: Broken.
                model: no-such-profile
                ---
                Broken.
                """);

        var result = holder().reload();

        assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(result.problems()).anyMatch(p -> p.contains(dir.resolve("agents/broken.md").toString())
                && p.contains("unknown model profile 'no-such-profile'"));
        assertThat(holder().current().version()).isEqualTo(good);
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "still working"}}""");
        assertThat(ctx.getBean(AgenticAssistant.class).chat(request("c1"), "hi").answer()).isEqualTo("still working");
    }

    @Test
    void reloadingUnchangedFilesKeepsTheGraph() {
        start(Map.of());
        String version = holder().current().version();

        var result = holder().reload();

        assertThat(result.outcome()).isEqualTo(Outcome.UNCHANGED);
        assertThat(holder().current().version()).isEqualTo(version);
    }

    @Test
    void aRequestInFlightFinishesOnTheGraphItStartedOn() throws Exception {
        write("agents/blocker.md", """
                ---
                id: blocker
                type: custom
                description: Waits.
                handler: blockingAgent
                ---
                """);
        start(Map.of());
        String v1 = holder().current().version();
        model("default").plan("""
                {"agentName": "blocker", "arguments": {"task": "wait"}}""", """
                {"agentName": "done", "arguments": {"response": "done"}}""");

        CompletableFuture<AssistantReply> inFlight = CompletableFuture.supplyAsync(
                () -> ctx.getBean(AgenticAssistant.class).chat(request("c1"), "wait for me"));
        assertThat(BLOCKER_ENTERED.await(10, TimeUnit.SECONDS)).isTrue();
        write("agents/zeta.md", specialist("zeta", "Zeta specialist."));
        assertThat(holder().reload().outcome()).isEqualTo(Outcome.SWAPPED);
        BLOCKER_RELEASE.countDown();

        assertThat(inFlight.get(10, TimeUnit.SECONDS).graphVersion()).isEqualTo(v1);
        assertThat(holder().current().version()).startsWith("2-");
    }

    @Test
    void theWatcherReloadsWhenAFileChanges() throws Exception {
        start(Map.of("agentic.reload.enabled", "true", "agentic.reload.debounce", "100ms"));

        write("agents/zeta.md", specialist("zeta", "Zeta specialist."));

        // native on Linux; the JDK polls about every 10 s on macOS
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!holder().current().version().startsWith("2-") && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(holder().current().version()).startsWith("2-");
        assertThat(holder().current().registeredSubAgentNames()).contains("zeta");
    }
}
