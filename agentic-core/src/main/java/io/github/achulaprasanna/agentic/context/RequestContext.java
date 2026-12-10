package io.github.achulaprasanna.agentic.context;

import dev.langchain4j.agentic.scope.AgenticScope;
import java.util.Objects;
import java.util.Optional;

/**
 * Everything the framework knows about one chat turn besides the message itself. It is written to the turn's
 * LangChain4j {@code AgenticScope} under {@link #SCOPE_KEY}, where tools and context contributors read it.
 *
 * @param conversationId the conversation the turn belongs to (LangChain4j memory id)
 * @param user           the user the turn runs for
 * @param page           the page the user is on, or {@code null} if unknown
 */
public record RequestContext(String conversationId, UserContext user, PageContext page) {

    /** AgenticScope key under which the current turn's {@code RequestContext} is stored. */
    public static final String SCOPE_KEY = "requestContext";

    public RequestContext {
        conversationId = UserContext.requireText(conversationId, "conversationId");
        Objects.requireNonNull(user, "user");
    }

    public static RequestContext of(String conversationId, UserContext user) {
        return new RequestContext(conversationId, user, null);
    }

    public RequestContext withPage(PageContext newPage) {
        return new RequestContext(conversationId, user, newPage);
    }

    /**
     * The current turn's context, for a {@code @Tool} method that declares an {@code AgenticScope} parameter
     * (LangChain4j injects the scope and leaves it out of the tool's schema).
     *
     * @throws IllegalStateException if the tool runs outside an agent call or the scope has no context: a wiring
     *     error, never something to work around by running without a user
     */
    public static RequestContext from(AgenticScope scope) {
        RequestContext context = scope == null ? null : scope.readState(SCOPE_KEY, null);
        if (context == null) {
            throw new IllegalStateException("No RequestContext in the AgenticScope: tools must run inside an agent"
                    + " call started by AgenticAssistant.chat(RequestContext, ...)");
        }
        return context;
    }

    public Optional<PageContext> pageContext() {
        return Optional.ofNullable(page);
    }
}
