package io.github.achulaprasanna.agentic.action;

import java.time.Duration;

/**
 * @param ttl            how long a change set can be confirmed, from its first proposal ({@code agentic.actions.ttl})
 * @param contextActions how many of a conversation's latest changes the supervisor sees in its context
 *                       ({@code agentic.actions.context-actions})
 * @param maxChanges     how many changes one change set may hold ({@code agentic.actions.max-changes}); a proposal
 *                       beyond it is refused with a message the model can act on
 */
public record ActionSettings(Duration ttl, int contextActions, int maxChanges) {

    public static final ActionSettings DEFAULTS = new ActionSettings(Duration.ofMinutes(30), 10, 20);

    public ActionSettings {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("agentic.actions.ttl must be > 0");
        }
        if (contextActions < 0) {
            throw new IllegalArgumentException("agentic.actions.context-actions must be >= 0");
        }
        if (maxChanges < 1) {
            throw new IllegalArgumentException("agentic.actions.max-changes must be >= 1");
        }
    }
}
