package io.github.achulaprasanna.agentic.system;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The current agent graph, swapped atomically on reload. A chat takes one snapshot ({@link #current()}) and finishes on
 * it, so a swap never affects a request in flight. A failed reload keeps the last good graph.
 *
 * <p>A new graph has a new LangChain4j supervisor, so the planner's scratch memory and AgenticScopes start fresh.
 * Conversations continue: their transcript, summary and entity register live outside the graph.
 */
public class AgenticSystemHolder {

    private static final Logger LOG = LoggerFactory.getLogger(AgenticSystemHolder.class);

    /** The outcome of {@link #reload()}. */
    public record ReloadResult(Outcome outcome, String version, List<String> problems) {
        public enum Outcome {
            SWAPPED,
            UNCHANGED,
            FAILED
        }
    }

    private final AgenticSystemFactory factory;
    private final AtomicReference<AgenticSystem> current;
    private final AtomicInteger sequence = new AtomicInteger(1);

    /** Builds the first graph; invalid definitions fail startup. */
    public AgenticSystemHolder(AgenticSystemFactory factory) {
        this.factory = factory;
        AgenticSystem first = factory.build(1);
        this.current = new AtomicReference<>(first);
        LOG.info("Agent graph {} built: supervisor '{}', sub-agents {}", first.version(), first.definition().id(),
                first.registeredSubAgentNames());
    }

    public AgenticSystem current() {
        return current.get();
    }

    /** Rebuilds from the current files and swaps the graph in if it is valid and something changed. */
    public synchronized ReloadResult reload() {
        AgenticSystem old = current.get();
        AgenticSystem next;
        try {
            next = factory.build(sequence.get() + 1);
        } catch (RuntimeException e) {
            List<String> problems = e instanceof io.github.achulaprasanna.agentic.definition.DefinitionException de
                    ? de.problems()
                    : List.of(String.valueOf(e.getMessage()));
            LOG.error("Agent reload failed; still using graph {}. Problems:\n - {}", old.version(),
                    String.join("\n - ", problems), e instanceof io.github.achulaprasanna.agentic.definition.DefinitionException
                            ? null
                            : e);
            return new ReloadResult(ReloadResult.Outcome.FAILED, old.version(), problems);
        }
        if (fingerprint(next).equals(fingerprint(old))) {
            LOG.debug("Agent files changed on disk but the loaded content is the same; keeping graph {}",
                    old.version());
            return new ReloadResult(ReloadResult.Outcome.UNCHANGED, old.version(), List.of());
        }
        sequence.incrementAndGet();
        current.set(next);
        LOG.info("Agent graph {} is live (was {}): supervisor '{}', sub-agents {}", next.version(), old.version(),
                next.definition().id(), next.registeredSubAgentNames());
        return new ReloadResult(ReloadResult.Outcome.SWAPPED, next.version(), List.of());
    }

    private static String fingerprint(AgenticSystem system) {
        String v = system.version();
        return v.substring(v.indexOf('-') + 1);
    }
}
