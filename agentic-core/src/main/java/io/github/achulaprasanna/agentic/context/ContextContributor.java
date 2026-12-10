package io.github.achulaprasanna.agentic.context;

/**
 * Supplies one named data block of the supervisor context. The supervisor definition (a template) places it with
 * {@code {{context: name}}}; the template decides which blocks appear, where, and how they are introduced. Register a
 * Spring bean to add a kind of context (e.g. the user's security groups) with no change to the framework.
 *
 * <p>Blocks are data: the renderer wraps them in {@code <data name="...">} tags, and the content must never be phrased
 * as instructions.
 */
public interface ContextContributor {

    /** The name used in {@code {{context: name}}}; letters, digits, '-' and '_'. */
    String name();

    /** The block's content for this turn; {@code null} or blank when there is nothing to say. */
    String contribute(ConversationContext context);
}
