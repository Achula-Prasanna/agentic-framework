package io.github.achulaprasanna.agentic.memory;

import io.github.achulaprasanna.agentic.SpecialistResult;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One answered turn of a conversation, as kept in the transcript (L0). No planner scratch, no raw tool data.
 *
 * @param number        1-based position in the conversation
 * @param at            when the turn was answered
 * @param userMessage   what the user wrote
 * @param answer        the answer the user got
 * @param invokedAgents the sub-agents the supervisor called, in order
 * @param results       the specialists' envelopes, in order
 */
public record Turn(
        int number,
        Instant at,
        String userMessage,
        String answer,
        List<String> invokedAgents,
        List<SpecialistResult> results) {

    public Turn {
        if (number < 1) {
            throw new IllegalArgumentException("number must be >= 1");
        }
        Objects.requireNonNull(at, "at");
        userMessage = userMessage == null ? "" : userMessage;
        answer = answer == null ? "" : answer;
        invokedAgents = List.copyOf(invokedAgents);
        results = List.copyOf(results);
    }

    /** The entities the specialists named in this turn, in order. */
    public List<EntityRef> entities() {
        return results.stream().flatMap(r -> r.response().entities().stream()).toList();
    }
}
