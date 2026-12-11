package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.invocation.InvocationContext;

/**
 * Turns a model's call of a tool that changes data into a proposal for the user to confirm, instead of executing it.
 * Implemented by {@code ActionService}.
 */
public interface WriteProposals {

    /**
     * @param agentId   the specialist calling the tool
     * @param tool      the tool (one that changes data)
     * @param arguments the call's arguments, as JSON
     * @param context   the call's LangChain4j context (gives the {@code AgenticScope} and so the caller)
     * @return the tool result for the model: that the action awaits the user's confirmation, and its id
     * @throws ToolFailure if the call can't be proposed (invalid arguments, unknown item); the model gets the message
     */
    String propose(String agentId, CatalogTool tool, String arguments, InvocationContext context);

    /** For catalogs without write handling: every proposal is refused. */
    WriteProposals NONE = (agentId, tool, arguments, context) -> {
        throw new ToolFailure("not_supported", "Tools that change data are not enabled.");
    };
}
