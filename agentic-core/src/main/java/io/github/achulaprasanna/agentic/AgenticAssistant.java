package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Facade of the framework. Sends the user message to the LangChain4j supervisor and returns its answer plus the
 * sub-agents it chose to invoke. Java enforces only the wall-clock timeout here; the iteration limit is enforced by
 * LangChain4j ({@code maxAgentsInvocations}).
 */
public class AgenticAssistant implements AutoCloseable {

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    private final AgenticSystem system;
    private final AgenticLimits limits;
    /** Java 17 compatible (no virtual threads): one daemon platform thread per in-flight chat call. */
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread t = new Thread(runnable, "agentic-chat-" + THREAD_COUNTER.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    /** One turn at a time per conversation: the scope, memory and recorder are per conversation id. */
    private final Map<String, ReentrantLock> conversationLocks = new ConcurrentHashMap<>();

    public AgenticAssistant(AgenticSystem system, AgenticLimits limits) {
        this.system = system;
        this.limits = limits;
    }

    public AssistantReply chat(String conversationId, String userMessage) {
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(userMessage, "userMessage");
        ReentrantLock lock = conversationLocks.computeIfAbsent(conversationId, k -> new ReentrantLock());
        lock.lock();
        try {
            system.recorder().reset(conversationId);
            Future<String> call = executor.submit(() -> system.supervisor().chat(conversationId, userMessage));
            try {
                String answer = call.get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
                return new AssistantReply(answer, system.recorder().drain(conversationId));
            } catch (TimeoutException e) {
                call.cancel(true);
                system.recorder().drain(conversationId);
                throw new AgenticException("no answer within " + limits.timeout() + " (conversation "
                        + conversationId + ")", e);
            } catch (ExecutionException e) {
                system.recorder().drain(conversationId);
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new AgenticException("agent invocation failed", cause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                call.cancel(true);
                throw new AgenticException("interrupted", e);
            }
        } finally {
            lock.unlock();
        }
    }

    public AgenticSystem system() {
        return system;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
