package io.github.achulaprasanna.agentic.action;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Pending actions in memory: lost on restart (Phase 4 adds persistent stores). */
public class InMemoryPendingActionStore implements PendingActionStore {

    private final Map<String, PendingAction> actions = new ConcurrentHashMap<>();

    @Override
    public void insert(PendingAction action) {
        if (actions.putIfAbsent(action.id(), action) != null) {
            throw new IllegalArgumentException("action " + action.id() + " exists");
        }
    }

    @Override
    public Optional<PendingAction> find(String actionId) {
        return Optional.ofNullable(actions.get(actionId));
    }

    @Override
    public boolean transition(String actionId, ActionStatus expected, PendingAction updated) {
        boolean[] done = {false};
        actions.computeIfPresent(actionId, (id, current) -> {
            if (current.status() != expected) {
                return current;
            }
            done[0] = true;
            return updated;
        });
        return done[0];
    }

    @Override
    public List<PendingAction> recent(String conversationId, int limit) {
        return actions.values().stream()
                .filter(a -> a.conversationId().equals(conversationId))
                .sorted(Comparator.comparing(PendingAction::proposedAt).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public void release(String conversationId) {
        actions.values().removeIf(a -> a.conversationId().equals(conversationId));
    }
}
