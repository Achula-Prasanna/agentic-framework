package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.Turn;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * What {@link ContextContributor}s render the supervisor context from, for one turn.
 *
 * @param request     who is asking, from which page
 * @param now         the current time in the user's time zone
 * @param recentTurns the turns not yet in the summary (L1), oldest first
 * @param summary     the rolling summary of older turns (L2), if any
 * @param entities    the entity register (L3), most recently mentioned first
 * @param totalTurns  how many turns the conversation has so far
 */
public record ConversationContext(
        RequestContext request,
        ZonedDateTime now,
        List<Turn> recentTurns,
        Optional<ConversationSummary> summary,
        List<EntityRegister.Entry> entities,
        int totalTurns) {

    public ConversationContext {
        recentTurns = List.copyOf(recentTurns);
        entities = List.copyOf(entities);
    }
}
