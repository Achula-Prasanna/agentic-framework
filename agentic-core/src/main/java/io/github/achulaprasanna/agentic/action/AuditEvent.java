package io.github.achulaprasanna.agentic.action;

import java.time.Instant;

/**
 * One step in an action's life, for the audit trail: who, when, what, with which arguments and outcome.
 *
 * @param type      the status the action entered ({@code PROPOSED}, {@code CONFIRMED}, {@code EXECUTED}, ...)
 * @param detail    the outcome or reason, or {@code null}
 */
public record AuditEvent(
        Instant at,
        ActionStatus type,
        String actionId,
        String conversationId,
        String userId,
        String agentId,
        String toolName,
        String arguments,
        String detail) {

    static AuditEvent of(Instant at, PendingAction action, String detail) {
        return new AuditEvent(at, action.status(), action.id(), action.conversationId(), action.userId(),
                action.agentId(), action.toolName(), action.arguments(), detail);
    }
}
