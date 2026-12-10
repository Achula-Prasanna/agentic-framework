package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import java.util.Map;
import java.util.List;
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

    /**
     * When the supervisor stops at its invocation limit, LangChain4j returns the last sub-agent output, i.e. an
     * envelope's JSON. The user gets that envelope's {@code answer} instead. Exact match only: no interpretation.
     */
    static String userFacing(String answer, List<SpecialistResult> results) {
        if (!results.isEmpty()) {
            SpecialistResult last = results.get(results.size() - 1);
            if (last.response().toString().equals(answer)) {
                return last.response().answer();
            }
        }
        return answer;
    }

    /**
     * Runs one chat turn.
     *
     * @param context     who is asking, in which conversation, from which page
     * @param userMessage the user's message, passed to the supervisor unchanged
     */
    public AssistantReply chat(RequestContext context, String userMessage) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(userMessage, "userMessage");
        String conversationId = context.conversationId();
        ReentrantLock lock = conversationLocks.computeIfAbsent(conversationId, k -> new ReentrantLock());
        lock.lock();
        try {
            system.recorder().reset(conversationId);
            Future<String> call = executor.submit(
                    () -> system.supervisor().chat(conversationId, userMessage, context));
            try {
                String answer = call.get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
                List<SpecialistResult> results = system.recorder().drainResults(conversationId);
                return new AssistantReply(userFacing(answer, results), system.recorder().drain(conversationId),
                        results);
            } catch (TimeoutException e) {
                call.cancel(true);
                system.recorder().reset(conversationId);
                throw new AgenticException("no answer within " + limits.timeout() + " (conversation "
                        + conversationId + ")", e);
            } catch (ExecutionException e) {
                system.recorder().reset(conversationId);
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
