package io.github.achulaprasanna.agentic.action;

import java.util.List;

/**
 * The audit trail of actions: every proposal, decision (confirm, cancel, expiry, supersession), execution and result.
 * Append-only. Phase 5 keeps it in memory ({@link InMemoryAuditStore}) and logs every event; Phase 4 persists it.
 */
public interface AuditStore {

    void append(AuditEvent event);

    /** One action's trail, oldest first. */
    List<AuditEvent> trail(String actionId);
}
