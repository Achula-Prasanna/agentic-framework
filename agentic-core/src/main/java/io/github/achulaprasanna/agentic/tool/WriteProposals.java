package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.invocation.InvocationContext;

/**
 * Turns a model's call of a tool that changes data into a proposal for the user to confirm, instead of executing it.
 * Implemented by {@code ActionService}.
 */
public interface WriteProposals {

    /**
     * What a proposal call produced.
     *
     * @param resultText what the model gets: that the change awaits the user's confirmation, and its id
     * @param recorded   {@code true} if a new change was recorded; {@code false} if it was already in the change set
     */
    record Proposal(String resultText, boolean recorded) {}

    /**
     * @param agentId   the specialist calling the tool
     * @param tool      the tool (one that changes data)
     * @param arguments the call's arguments, as JSON
     * @param context   the call's LangChain4j context (gives the {@code AgenticScope} and so the caller)
     * @throws ToolFailure if the call can't be proposed (invalid arguments, unknown item, change set full); the model
     *     gets the message
     */
    Proposal propose(String agentId, CatalogTool tool, String arguments, InvocationContext context);

    /**
     * How many new changes one turn can record (the change-set size). New changes don't use an agent's tool-call
     * budget, so this bounds an agent's proposal calls instead.
     */
    default int maxChanges() {
        return 0;
    }

    /** For catalogs without write handling: every proposal is refused. */
    WriteProposals NONE = (agentId, tool, arguments, context) -> {
        throw new ToolFailure("not_supported", "Tools that change data are not enabled.");
    };
}
