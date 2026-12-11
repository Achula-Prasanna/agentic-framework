package io.github.achulaprasanna.agentic.action;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Audit events in memory, each also logged on {@code io.github.achulaprasanna.agentic.audit} (INFO). */
public class InMemoryAuditStore implements AuditStore {

    private static final Logger AUDIT = LoggerFactory.getLogger("io.github.achulaprasanna.agentic.audit");

    private final List<AuditEvent> events = new CopyOnWriteArrayList<>();

    @Override
    public void append(AuditEvent event) {
        events.add(event);
        AUDIT.info("action={} status={} user={} conversation={} agent={} tool={} arguments={} detail={}",
                event.actionId(), event.type(), event.userId(), event.conversationId(), event.agentId(),
                event.toolName(), event.arguments(), event.detail());
    }

    @Override
    public List<AuditEvent> trail(String actionId) {
        return events.stream().filter(e -> e.actionId().equals(actionId)).toList();
    }
}
