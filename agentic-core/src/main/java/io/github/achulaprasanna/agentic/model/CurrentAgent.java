package io.github.achulaprasanna.agentic.model;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Which agent the current thread is running, for attributing model calls in the usage log. Maintained by the
 * framework's {@code AgentListener}; LangChain4j runs an agent's model calls on the thread that invokes the agent.
 */
public final class CurrentAgent {

    private static final ThreadLocal<Deque<String>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private CurrentAgent() {}

    public static void enter(String agentName) {
        STACK.get().push(agentName);
    }

    public static void exit() {
        Deque<String> stack = STACK.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            STACK.remove();
        }
    }

    /** Forgets anything left on this thread (pooled threads start each chat call clean). */
    public static void reset() {
        STACK.remove();
    }

    /** The innermost agent, or {@code "-"} outside any agent (e.g. the summarizer). */
    public static String name() {
        String name = STACK.get().peek();
        return name == null ? "-" : name;
    }
}
