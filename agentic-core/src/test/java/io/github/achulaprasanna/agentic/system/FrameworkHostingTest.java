package io.github.achulaprasanna.agentic.system;

import static io.github.achulaprasanna.agentic.support.TestUsers.request;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import dev.langchain4j.model.TokenCountEstimator;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.task.TaskDecorator;

/** How the framework behaves inside a host: thread context, bean types, memory over time. */
class FrameworkHostingTest {

    /** Request-bound state a host keeps in a thread local (e.g. the logged-in user). */
    static final ThreadLocal<String> CALLER = new ThreadLocal<>();
    static final List<String> SEEN_BY_AGENT = new CopyOnWriteArrayList<>();

    @Configuration
    @EnableAgenticFramework
    static class HostConfig {
        @Bean
        ScriptedModelProvider scriptedModelProvider() {
            return new ScriptedModelProvider();
        }

        /** The echo agent of the test definitions; records what it sees of the caller's thread local. */
        @Bean
        CustomAgent testEcho() {
            return (task, scope) -> {
                SEEN_BY_AGENT.add(String.valueOf(CALLER.get()));
                return "echo: " + task;
            };
        }
    }

    /** A host that already has a Clock injected by type. */
    @Configuration
    static class HostWithItsOwnClock {
        @Bean
        Clock hostClock() {
            return Clock.systemDefaultZone();
        }

        @Bean
        ClockUser clockUser() {
            return new ClockUser();
        }
    }

    static class ClockUser {
        @Autowired
        Clock clock;
    }

    /** Copies the caller's thread local to the worker, as a host would do for its security context. */
    @Configuration
    static class DecoratorConfig {
        @Bean
        TaskDecorator agenticTaskDecorator() {
            return runnable -> {
                String caller = CALLER.get();
                return () -> {
                    CALLER.set(caller);
                    try {
                        runnable.run();
                    } finally {
                        CALLER.remove();
                    }
                };
            };
        }
    }

    private AnnotationConfigApplicationContext ctx;

    @AfterEach
    void close() {
        SEEN_BY_AGENT.clear();
        CALLER.remove();
        if (ctx != null) {
            ctx.close();
        }
    }

    private void start(Map<String, Object> overrides, Class<?>... extra) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.skills.location", "classpath:/test-skills/",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(HostConfig.class);
        if (extra.length > 0) {
            ctx.register(extra);
        }
        ctx.refresh();
    }

    private ScriptedChatModel planner() {
        return ctx.getBean(ScriptedModelProvider.class).model("default");
    }

    private void callEcho(String conversationId) {
        planner().plan("""
                {"agentName": "echo", "arguments": {"task": "ping"}}""", """
                {"agentName": "done", "arguments": {"response": "pong"}}""");
        ctx.getBean(AgenticAssistant.class).chat(request(conversationId), "ping");
    }

    @Test
    void theHostsTaskDecoratorCarriesThreadContextToTheAgents() {
        start(Map.of(), DecoratorConfig.class);
        CALLER.set("pat");

        callEcho("c1");

        assertThat(SEEN_BY_AGENT).containsExactly("pat");
    }

    @Test
    void withoutADecoratorThreadContextStaysOnTheCallersThread() {
        start(Map.of());
        CALLER.set("pat");

        callEcho("c1");

        assertThat(SEEN_BY_AGENT).containsExactly("null");
    }

    @Test
    void theFrameworkAddsNoBeanOfAGenericTypeSoAHostsOwnBeansStillResolve() {
        start(Map.of(), HostWithItsOwnClock.class);

        assertThat(ctx.getBeanNamesForType(Clock.class)).containsExactly("hostClock");
        assertThat(ctx.getBeanNamesForType(TokenCountEstimator.class)).isEmpty();
        assertThat(ctx.getBeanNamesForType(AutoCloseable.class))
                .allSatisfy(name -> assertThat(ctx.getType(name).getPackageName()).startsWith("io.github.achulaprasanna"));
        assertThat(ctx.getBean(ClockUser.class).clock).isSameAs(ctx.getBean("hostClock"));
    }

    @Test
    void endConversationForgetsTheConversation() {
        start(Map.of());
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        callEcho("c1");
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
        assertThat(assistant.activeConversations()).isEqualTo(1);

        assistant.endConversation("c1");

        assertThat(assistant.transcript().turns("c1")).isEmpty();
        assertThat(assistant.activeConversations()).isZero();
        // the same id starts over: the next context has no earlier turns
        callEcho("c1");
        String context = ((dev.langchain4j.data.message.SystemMessage) planner().requests()
                .get(planner().requests().size() - 2).messages().get(0)).text();
        assertThat(context).contains("TURNS: <data name=\"recentTurns\">\n(none)\n</data>");
    }

    @Test
    void idleConversationsAreReleasedAutomatically() throws InterruptedException {
        start(Map.of("agentic.memory.idle-timeout", "1ms"));
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        callEcho("c1");

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (assistant.activeConversations() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }

        assertThat(assistant.activeConversations()).isZero();
        assertThat(assistant.transcript().turns("c1")).isEmpty();
    }

    @Test
    void anIdleTimeoutOfZeroKeepsConversations() throws InterruptedException {
        start(Map.of("agentic.memory.idle-timeout", "0s"));
        AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
        callEcho("c1");

        Thread.sleep(1500);

        assertThat(assistant.activeConversations()).isEqualTo(1);
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
    }
}
