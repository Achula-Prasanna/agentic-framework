package io.github.achulaprasanna.agentic.system;

import java.time.Duration;

/**
 * Basic limits enforced by Java.
 *
 * @param maxIterations     max sub-agent invocations per user message (LangChain4j {@code maxAgentsInvocations})
 * @param timeout           wall-clock limit for one {@code chat(...)} call
 */
public record AgenticLimits(int maxIterations, Duration timeout) {

    public static final AgenticLimits DEFAULTS = new AgenticLimits(6, Duration.ofSeconds(120));

    public AgenticLimits {
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be >= 1");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be > 0");
        }
    }
}
