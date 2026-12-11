package io.github.achulaprasanna.agentic.action;

import java.time.Duration;

/**
 * @param ttl            how long a proposal can be confirmed ({@code agentic.actions.ttl})
 * @param contextActions how many of a conversation's latest actions the supervisor sees in its context
 *                       ({@code agentic.actions.context-actions})
 */
public record ActionSettings(Duration ttl, int contextActions) {

    public static final ActionSettings DEFAULTS = new ActionSettings(Duration.ofMinutes(30), 3);

    public ActionSettings {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("agentic.actions.ttl must be > 0");
        }
        if (contextActions < 0) {
            throw new IllegalArgumentException("agentic.actions.context-actions must be >= 0");
        }
    }
}
