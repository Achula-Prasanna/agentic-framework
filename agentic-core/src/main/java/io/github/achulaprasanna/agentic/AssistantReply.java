package io.github.achulaprasanna.agentic;

import java.util.List;

/**
 * @param answer         the supervisor's final, user-facing answer
 * @param invokedAgents  names of the sub-agents LangChain4j invoked for this message, in order (for debugging);
 *                       empty when the supervisor answered by itself
 */
public record AssistantReply(String answer, List<String> invokedAgents) {

    public AssistantReply {
        invokedAgents = List.copyOf(invokedAgents);
    }
}
