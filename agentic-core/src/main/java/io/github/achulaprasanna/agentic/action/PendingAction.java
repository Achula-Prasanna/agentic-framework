package io.github.achulaprasanna.agentic.action;

import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A change an agent proposed and the user has to decide on. The model never executes a tool that changes data:
 * calling one creates this record, and only {@link ActionService} executes it, after the user confirmed.
 *
 * <p>Every change proposed in one turn belongs to the same <b>change set</b>: the user decides on the set at once
 * (one confirmation card), and its confirmed changes run in {@code position} order.
 *
 * @param id             unique id, shown to the user's UI (the confirmation card) and to the model
 * @param conversationId where it was proposed
 * @param changeSetId    the change set it belongs to: the changes proposed in the same turn
 * @param position       its place in the change set, from 1, in the order it was proposed (and is executed)
 * @param userId         who may decide on it (the user of the proposing turn)
 * @param agentId        the specialist that proposed it
 * @param toolName       the tool to execute on confirmation
 * @param arguments      the tool call's arguments, as JSON, checked against the tool's parameters
 * @param summary        what will happen, in words for the user (from {@link ActionPreconditions}, or the call)
 * @param entities       the items it changes, for links on the confirmation card
 * @param version        the version of the data it is based on, checked again before executing; {@code null} if
 *                       the tool's preconditions don't track one
 * @param proposedAt     when it was proposed
 * @param expiresAt      after this it can no longer be confirmed
 * @param status         where it is in its lifecycle
 * @param decidedAt      when it left {@code PROPOSED}, or {@code null}
 * @param outcome        the result or the reason it was not executed, for the user and the model; or {@code null}
 */
public record PendingAction(
        String id,
        String conversationId,
        String changeSetId,
        int position,
        String userId,
        String agentId,
        String toolName,
        String arguments,
        String summary,
        List<EntityRef> entities,
        String version,
        Instant proposedAt,
        Instant expiresAt,
        ActionStatus status,
        Instant decidedAt,
        String outcome) {

    public PendingAction {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(changeSetId, "changeSetId");
        if (position < 1) {
            throw new IllegalArgumentException("position must be >= 1");
        }
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(status, "status");
        entities = entities == null ? List.of() : List.copyOf(entities);
    }

    /** The same action in another status. */
    public PendingAction with(ActionStatus newStatus, Instant at, String newOutcome) {
        return new PendingAction(id, conversationId, changeSetId, position, userId, agentId, toolName, arguments, summary, entities, version,
                proposedAt, expiresAt, newStatus,
                newStatus == ActionStatus.PROPOSED ? null : decidedAt != null ? decidedAt : at,
                newOutcome == null ? outcome : newOutcome);
    }

    public boolean isExpiredAt(Instant now) {
        return status.isOpen() && !now.isBefore(expiresAt);
    }
}
