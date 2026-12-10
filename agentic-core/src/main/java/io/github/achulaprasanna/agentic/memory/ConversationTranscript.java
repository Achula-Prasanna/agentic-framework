package io.github.achulaprasanna.agentic.memory;

import java.util.List;
import java.util.Optional;

/**
 * Where a conversation's turns (L0, the source of truth) and its rolling summary (L2) are kept. Phase 2 keeps them in
 * memory ({@link InMemoryConversationTranscript}); Phase 4 persists them. A host may register its own bean.
 */
public interface ConversationTranscript {

    /** Appends an answered turn; its number must be the next one. */
    void append(String conversationId, Turn turn);

    /** All turns, oldest first; empty for an unknown conversation. */
    List<Turn> turns(String conversationId);

    Optional<ConversationSummary> summary(String conversationId);

    void saveSummary(String conversationId, ConversationSummary summary);

    /**
     * The conversation has ended or been idle too long: free what this store keeps in memory for it. An in-memory
     * store forgets the conversation; a persistent store keeps the data and only drops caches. Default: nothing.
     */
    default void release(String conversationId) {}
}
