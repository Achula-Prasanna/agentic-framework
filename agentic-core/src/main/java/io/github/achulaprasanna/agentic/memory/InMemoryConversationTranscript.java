package io.github.achulaprasanna.agentic.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Transcript and summaries in memory. Lost on restart; a released conversation (ended, or idle past
 * {@code agentic.memory.idle-timeout}) is forgotten.
 */
public class InMemoryConversationTranscript implements ConversationTranscript {

    private final Map<String, List<Turn>> turns = new ConcurrentHashMap<>();
    private final Map<String, ConversationSummary> summaries = new ConcurrentHashMap<>();

    @Override
    public void append(String conversationId, Turn turn) {
        List<Turn> list = turns.computeIfAbsent(conversationId, k -> new ArrayList<>());
        synchronized (list) {
            if (turn.number() != list.size() + 1) {
                throw new IllegalArgumentException("turn " + turn.number() + " is not the next turn of conversation "
                        + conversationId + " (" + (list.size() + 1) + ")");
            }
            list.add(turn);
        }
    }

    @Override
    public List<Turn> turns(String conversationId) {
        List<Turn> list = turns.get(conversationId);
        if (list == null) {
            return List.of();
        }
        synchronized (list) {
            return List.copyOf(list);
        }
    }

    @Override
    public Optional<ConversationSummary> summary(String conversationId) {
        return Optional.ofNullable(summaries.get(conversationId));
    }

    @Override
    public void release(String conversationId) {
        turns.remove(conversationId);
        summaries.remove(conversationId);
    }

    @Override
    public void saveSummary(String conversationId, ConversationSummary summary) {
        summaries.put(conversationId, summary);
    }
}
