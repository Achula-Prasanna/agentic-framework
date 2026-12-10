package io.github.achulaprasanna.agentic.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ReflexModelProvider;
import io.github.achulaprasanna.agentic.system.CustomAgent;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

/** Phase 3a: limits, conversation-busy, cancellation, timeouts, events and load. */
class TurnExecutionTest {

    /** Messages "block:<key>" make the echo agent wait on that key's gate; anything else answers at once. */
    static final Map<String, CountDownLatch> GATES = new ConcurrentHashMap<>();
    static final Map<String, CountDownLatch> ENTERED = new ConcurrentHashMap<>();
    static final List<String> INTERRUPTED = new CopyOnWriteArrayList<>();
    static final AtomicInteger RUNNING = new AtomicInteger();
    static final AtomicInteger PEAK = new AtomicInteger();

    @Configuration
    @EnableAgenticFramework
    static class Config {
        @Bean
        ReflexModelProvider reflexModelProvider() {
            return new ReflexModelProvider();
        }

        @Bean
        CustomAgent testEcho() {
            return (task, scope) -> {
                int now = RUNNING.incrementAndGet();
                PEAK.accumulateAndGet(now, Math::max);
                try {
                    if (task.startsWith("block:")) {
                        String key = task.substring("block:".length());
                        entered(key).countDown();
                        try {
                            if (!gate(key).await(20, TimeUnit.SECONDS)) {
                                return "gate never opened";
                            }
                        } catch (InterruptedException e) {
                            INTERRUPTED.add(key);
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("interrupted", e);
                        }
                    }
                    return "echo " + task;
                } finally {
                    RUNNING.decrementAndGet();
                }
            };
        }
    }

    static CountDownLatch gate(String key) {
        return GATES.computeIfAbsent(key, k -> new CountDownLatch(1));
    }

    static CountDownLatch entered(String key) {
        return ENTERED.computeIfAbsent(key, k -> new CountDownLatch(1));
    }

    private AnnotationConfigApplicationContext ctx;
    private AgenticAssistant assistant;

    @AfterEach
    void close() {
        GATES.values().forEach(CountDownLatch::countDown);
        if (ctx != null) {
            ctx.close();
        }
        GATES.clear();
        ENTERED.clear();
        INTERRUPTED.clear();
        RUNNING.set(0);
        PEAK.set(0);
    }

    private void start(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models-reflex.yaml",
                "agentic.skills.location", "classpath:/test-skills/",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(Config.class);
        ctx.refresh();
        assistant = ctx.getBean(AgenticAssistant.class);
    }

    static RequestContext as(String user, String conversation) {
        return RequestContext.of(conversation,
                new UserContext(user, user, Locale.US, ZoneId.of("UTC")));
    }

    /** Starts a turn that blocks in the echo agent until {@code release(key)}; waits until it is inside. */
    private TurnHandle blocked(String user, String conversation, String key) throws InterruptedException {
        TurnHandle turn = assistant.submit(as(user, conversation), "block:" + key, null);
        assertThat(entered(key).await(10, TimeUnit.SECONDS)).as("turn " + key + " started").isTrue();
        return turn;
    }

    private static void release(String key) {
        gate(key).countDown();
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (assistant.turnStats().running() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(assistant.turnStats().running()).isZero();
    }

    @Test
    void aTurnRunsOffTheCallersThreadAndAnswers() throws Exception {
        start(Map.of());

        TurnHandle turn = assistant.submit(as("pat", "c1"), "hello", null);

        AssistantReply reply = turn.result().get(10, TimeUnit.SECONDS);
        assertThat(reply.answer()).isEqualTo("done: echo hello");
        assertThat(turn.state()).isEqualTo(TurnHandle.State.COMPLETED);
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
        assertThat(assistant.turnStats().completed()).isEqualTo(1);
    }

    @Test
    void theServerLimitRejectsTheNextTurnAtOnce() throws Exception {
        start(Map.of("agentic.execution.max-concurrent-turns", "2",
                "agentic.execution.max-concurrent-turns-per-user", "5"));
        TurnHandle a = blocked("u1", "c1", "a");
        TurnHandle b = blocked("u2", "c2", "b");

        assertThatThrownBy(() -> assistant.submit(as("u3", "c3"), "hello", null))
                .isInstanceOfSatisfying(TurnRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnRejectedException.Reason.SERVER_BUSY))
                .hasMessageContaining("the assistant is busy (2 turns running)");

        release("a");
        release("b");
        a.result().get(10, TimeUnit.SECONDS);
        b.result().get(10, TimeUnit.SECONDS);
        awaitIdle();
        assertThat(assistant.submit(as("u3", "c3"), "hello", null).result().get(10, TimeUnit.SECONDS).answer())
                .isEqualTo("done: echo hello");
        assertThat(assistant.turnStats().rejected().get(TurnRejectedException.Reason.SERVER_BUSY)).isEqualTo(1);
    }

    @Test
    void theUserLimitRejectsThatUserOnly() throws Exception {
        start(Map.of("agentic.execution.max-concurrent-turns", "5",
                "agentic.execution.max-concurrent-turns-per-user", "1"));
        blocked("pat", "c1", "a");

        assertThatThrownBy(() -> assistant.submit(as("pat", "c2"), "hello", null))
                .isInstanceOfSatisfying(TurnRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnRejectedException.Reason.USER_BUSY));
        // another user still gets through
        assertThat(assistant.submit(as("kim", "c3"), "hello", null).result().get(10, TimeUnit.SECONDS).answer())
                .isEqualTo("done: echo hello");
        assertThat(assistant.turnStats().runningPerUser()).containsExactly(Map.entry("pat", 1));
    }

    @Test
    void aConversationRunsOneTurnAtATime() throws Exception {
        start(Map.of());
        TurnHandle first = blocked("pat", "c1", "a");

        assertThatThrownBy(() -> assistant.submit(as("pat", "c1"), "second", null))
                .isInstanceOfSatisfying(TurnRejectedException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnRejectedException.Reason.CONVERSATION_BUSY));
        assertThatThrownBy(() -> assistant.chat(as("pat", "c1"), "second"))
                .isInstanceOf(TurnRejectedException.class);

        release("a");
        first.result().get(10, TimeUnit.SECONDS);
        awaitIdle();
        // once it finished, the conversation takes the next message
        assertThat(assistant.chat(as("pat", "c1"), "second").answer()).isEqualTo("done: echo second");
        assertThat(assistant.transcript().turns("c1")).extracting(t -> t.userMessage())
                .containsExactly("block:a", "second");
    }

    @Test
    void cancelStopsTheTurnFreesEverythingAndRecordsNothing() throws Exception {
        start(Map.of());
        List<String> events = new CopyOnWriteArrayList<>();
        TurnHandle turn = assistant.submit(as("pat", "c1"), "block:a", recording(events));
        assertThat(entered("a").await(10, TimeUnit.SECONDS)).isTrue();

        long t0 = System.nanoTime();
        assertThat(turn.cancel()).isTrue();

        assertThatThrownBy(() -> turn.result().get(1, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().isInstanceOfSatisfying(TurnCancelledException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnCancelledException.Reason.CANCELLED));
        awaitIdle();
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(1));
        assertThat(INTERRUPTED).containsExactly("a"); // the worker was interrupted
        assertThat(turn.state()).isEqualTo(TurnHandle.State.CANCELLED);
        assertThat(turn.cancel()).isFalse();
        assertThat(assistant.transcript().turns("c1")).isEmpty();
        assertThat(assistant.turnStats().cancelled()).isEqualTo(1);
        assertThat(events).containsExactly("started", "progress:echo", "cancelled:CANCELLED");
        // the conversation works again
        assertThat(assistant.chat(as("pat", "c1"), "again").answer()).isEqualTo("done: echo again");
        assertThat(assistant.transcript().turns("c1")).singleElement().satisfies(t -> {
            assertThat(t.number()).isEqualTo(1);
            assertThat(t.userMessage()).isEqualTo("again");
        });
    }

    @Test
    void theTimeoutCancelsTheTurn() throws Exception {
        start(Map.of("agentic.limits.timeout", "300ms"));

        assertThatThrownBy(() -> assistant.chat(as("pat", "c1"), "block:a"))
                .isInstanceOfSatisfying(TurnCancelledException.class,
                        e -> assertThat(e.reason()).isEqualTo(TurnCancelledException.Reason.TIMED_OUT))
                .hasMessageContaining("no answer within the turn timeout");
        awaitIdle();
        assertThat(INTERRUPTED).containsExactly("a");
        assertThat(assistant.transcript().turns("c1")).isEmpty();
        assertThat(assistant.turnStats().timedOut()).isEqualTo(1);
    }

    @Test
    void theListenerSeesTheTurnInOrder() throws Exception {
        start(Map.of());
        List<String> events = new CopyOnWriteArrayList<>();

        assistant.submit(as("pat", "c1"), "hello", recording(events)).result().get(10, TimeUnit.SECONDS);

        assertThat(events).containsExactly("started", "progress:echo", "finished:done: echo hello");
    }

    @Test
    void endConversationCancelsARunningTurn() throws Exception {
        start(Map.of());
        assistant.chat(as("pat", "c1"), "first");
        TurnHandle running = blocked("pat", "c1-other", "x"); // another conversation keeps running
        TurnHandle turn = blocked("pat", "c2", "a");

        assistant.endConversation("c2");

        assertThat(turn.state()).isEqualTo(TurnHandle.State.CANCELLED);
        assertThat(assistant.activeTurn("c2")).isEmpty();
        assertThat(running.state()).isEqualTo(TurnHandle.State.RUNNING);
        assertThat(assistant.transcript().turns("c1")).hasSize(1);
        release("x");
    }

    @Test
    void underLoadTheLimitHoldsAndCallersReturnAtOnce() throws Exception {
        start(Map.of("agentic.execution.max-concurrent-turns", "10",
                "agentic.execution.max-concurrent-turns-per-user", "100"));
        List<TurnHandle> admitted = new ArrayList<>();
        int rejected = 0;
        long slowestSubmitMillis = 0;

        for (int i = 0; i < 25; i++) {
            long t0 = System.nanoTime();
            try {
                admitted.add(assistant.submit(as("user" + i, "load-" + i), "block:load", null));
            } catch (TurnRejectedException e) {
                assertThat(e.reason()).isEqualTo(TurnRejectedException.Reason.SERVER_BUSY);
                rejected++;
            }
            slowestSubmitMillis = Math.max(slowestSubmitMillis, (System.nanoTime() - t0) / 1_000_000);
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (RUNNING.get() < 10 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }

        assertThat(admitted).hasSize(10);
        assertThat(rejected).isEqualTo(15);
        assertThat(slowestSubmitMillis).as("submit never waits for a turn").isLessThan(500);
        assertThat(assistant.turnStats().running()).isEqualTo(10);
        release("load");
        for (TurnHandle t : admitted) {
            assertThat(t.result().get(10, TimeUnit.SECONDS).answer()).isEqualTo("done: echo block:load");
        }
        assertThat(PEAK.get()).as("never more turns at once than the limit").isEqualTo(10);
        awaitIdle();
    }

    private static TurnListener recording(List<String> events) {
        return new TurnListener() {
            @Override
            public void started(TurnHandle turn) {
                events.add("started");
            }

            @Override
            public void progress(TurnHandle turn, TurnEvent event) {
                events.add("progress:" + event.agent() + (event.isTool() ? "/" + event.tool() : ""));
            }

            @Override
            public void finished(TurnHandle turn, AssistantReply reply) {
                events.add("finished:" + reply.answer());
            }

            @Override
            public void failed(TurnHandle turn, Throwable error) {
                events.add("failed:" + error);
            }

            @Override
            public void cancelled(TurnHandle turn, TurnCancelledException.Reason reason) {
                events.add("cancelled:" + reason);
            }
        };
    }
}
