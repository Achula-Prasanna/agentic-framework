package io.github.achulaprasanna.agentic.context;

/**
 * The ABC page the user is on when sending a message, for example {@code ("project", "30123")}. It is passed to the
 * supervisor as data only; the LLM decides whether it is relevant to the request.
 *
 * @param entityType the kind of entity shown on the page, as ABC names it
 * @param entityId   the id of that entity
 */
public record PageContext(String entityType, String entityId) {

    public PageContext {
        entityType = UserContext.requireText(entityType, "entityType");
        entityId = UserContext.requireText(entityId, "entityId");
    }
}
