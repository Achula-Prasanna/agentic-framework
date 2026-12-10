package io.github.achulaprasanna.agentic.system;

import java.time.Duration;

/**
 * Basic limits enforced by Java.
 *
 * @param maxIterations     max sub-agent invocations per user message (LangChain4j {@code maxAgentsInvocations})
 * @param timeout           wall-clock limit for one {@code chat(...)} call
 * @param memoryMaxMessages size of the per-conversation message window of the supervisor
 */
public record AgenticLimits(int maxIterations, Duration timeout, int memoryMaxMessages) {

    public static final AgenticLimits DEFAULTS = new AgenticLimits(6, Duration.ofSeconds(120), 20);

    public AgenticLimits {
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be >= 1");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be > 0");
        }
        if (memoryMaxMessages < 2) {
            throw new IllegalArgumentException("memoryMaxMessages must be >= 2");
        }
    }
}
