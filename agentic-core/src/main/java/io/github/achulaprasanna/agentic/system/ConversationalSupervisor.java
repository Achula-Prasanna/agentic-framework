package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.context.RequestContext;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.scope.AgenticScopeAccess;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.V;
import dev.langchain4j.service.memory.ChatMemoryAccess;

/**
 * The one Java interface the framework needs: the typed entry point of the LangChain4j supervisor.
 *
 * <p>LangChain4j's built-in {@code SupervisorAgent} has no {@code @MemoryId} parameter, so every call would get a new,
 * ephemeral AgenticScope and no conversation memory. Declaring {@code @MemoryId} here makes LangChain4j keep one
 * AgenticScope and one planner chat memory per conversation id. The {@code request} variable name is required by
 * LangChain4j's {@code SupervisorPlanner}, which reads the user request from the scope key {@code "request"}.
 *
 * <p>The {@link RequestContext} is a call argument too, so LangChain4j writes it to the scope under
 * {@link RequestContext#SCOPE_KEY} on every turn, replacing the previous turn's value. Tools and agents read it from
 * there; the planner itself ignores it.
 */
public interface ConversationalSupervisor extends AgenticScopeAccess, ChatMemoryAccess {

    @Agent
    String chat(
            @MemoryId String conversationId,
            @V("request") String request,
            @V(RequestContext.SCOPE_KEY) RequestContext requestContext);
}
