package io.github.achulaprasanna.agentic.system;

import java.time.Duration;

/**
 * Basic limits enforced by Java.
 *
 * @param maxIterations     max sub-agent invocations per user message (LangChain4j {@code maxAgentsInvocations})
 * @param timeout           wall-clock limit for one {@code chat(...)} call
 * @param planRepairs       how often an invalid supervisor plan is sent back to the model before the turn fails
 */
public record AgenticLimits(int maxIterations, Duration timeout, int planRepairs) {

    public static final int DEFAULT_PLAN_REPAIRS = 1;
    public static final AgenticLimits DEFAULTS = new AgenticLimits(6, Duration.ofSeconds(120), DEFAULT_PLAN_REPAIRS);

    public AgenticLimits(int maxIterations, Duration timeout) {
        this(maxIterations, timeout, DEFAULT_PLAN_REPAIRS);
    }

    public AgenticLimits {
        if (planRepairs < 0) {
            throw new IllegalArgumentException("agentic.limits.plan-repairs must be >= 0");
        }
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be >= 1");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be > 0");
        }
    }
}
