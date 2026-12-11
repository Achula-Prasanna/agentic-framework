package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.action.PendingAction;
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
 * @param omittedTurns older verbatim turns left out to fit the context budget (still in the transcript)
 * @param actions     the conversation's latest proposed changes, newest first (open, executed, cancelled, ...)
 */
public record ConversationContext(
        RequestContext request,
        ZonedDateTime now,
        List<Turn> recentTurns,
        Optional<ConversationSummary> summary,
        List<EntityRegister.Entry> entities,
        int totalTurns,
        int omittedTurns,
        List<PendingAction> actions) {

    public ConversationContext {
        recentTurns = List.copyOf(recentTurns);
        entities = List.copyOf(entities);
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    public ConversationContext(RequestContext request, ZonedDateTime now, List<Turn> recentTurns,
            Optional<ConversationSummary> summary, List<EntityRegister.Entry> entities, int totalTurns,
            int omittedTurns) {
        this(request, now, recentTurns, summary, entities, totalTurns, omittedTurns, List.of());
    }

    public ConversationContext(RequestContext request, ZonedDateTime now, List<Turn> recentTurns,
            Optional<ConversationSummary> summary, List<EntityRegister.Entry> entities, int totalTurns) {
        this(request, now, recentTurns, summary, entities, totalTurns, 0, List.of());
    }

    ConversationContext withRecentTurns(List<Turn> turns, int omitted) {
        return new ConversationContext(request, now, turns, summary, entities, totalTurns, omitted, actions);
    }

    ConversationContext withEntities(List<EntityRegister.Entry> list) {
        return new ConversationContext(request, now, recentTurns, summary, list, totalTurns, omittedTurns, actions);
    }

    ConversationContext withSummary(Optional<ConversationSummary> s) {
        return new ConversationContext(request, now, recentTurns, s, entities, totalTurns, omittedTurns, actions);
    }
}
