package io.github.achulaprasanna.agentic.system;

import dev.langchain4j.agentic.scope.AgenticScope;

/**
 * A Java agent. Register an implementation as a Spring bean and add a definition file with {@code type: custom} and
 * {@code handler: <beanName>}; the file supplies the name and description the supervisor routes on.
 *
 * <p>The framework wraps the bean with LangChain4j's own non-AI agent mechanism
 * ({@code AgenticServices.nonAiAgentBuilder}), so to the supervisor it looks exactly like an LLM specialist: it
 * receives one {@value AgenticSystemBuilder#TASK_KEY} argument chosen by the supervisor and returns a result.
 */
@FunctionalInterface
public interface CustomAgent {

    /**
     * @param task  the instruction the supervisor wrote for this agent ({@code scope.readState("task")})
     * @param scope the LangChain4j AgenticScope of the current conversation, for advanced use
     * @return the agent's answer; its {@code toString()} is what the supervisor reads
     */
    Object handle(String task, AgenticScope scope) throws Exception;
}
