package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.action.PendingAction;
import java.util.List;

/**
 * @param answer         the supervisor's final, user-facing answer
 * @param invokedAgents  names of the sub-agents LangChain4j invoked for this message, in order (for debugging);
 *                       empty when the supervisor answered by itself
 * @param specialistResults the envelopes specialists returned, in order (for the transcript, the entity register and
 *                       debugging; the user sees only {@code answer})
 * @param graphVersion   the agent graph that answered ({@code <sequence>-<hash>}, see hot reload)
 * @param proposedActions changes proposed in this turn, waiting for the user's confirmation: the data for the
 *                       confirmation card (from the framework, not from the model's wording)
 */
public record AssistantReply(
        String answer,
        List<String> invokedAgents,
        List<SpecialistResult> specialistResults,
        String graphVersion,
        List<PendingAction> proposedActions) {

    public AssistantReply {
        invokedAgents = List.copyOf(invokedAgents);
        specialistResults = List.copyOf(specialistResults);
        proposedActions = proposedActions == null ? List.of() : List.copyOf(proposedActions);
    }

    /** A reply without proposed actions. */
    public AssistantReply(
            String answer, List<String> invokedAgents, List<SpecialistResult> specialistResults, String graphVersion) {
        this(answer, invokedAgents, specialistResults, graphVersion, List.of());
    }
}
