package io.github.achulaprasanna.agentic.execution;

/**
 * Progress inside a running turn, from LangChain4j's agent listener: a sub-agent or a tool started.
 *
 * @param agent the agent (sub-agent name, or the agent calling the tool)
 * @param tool  the tool being called, or {@code null} when the event is an agent starting
 */
public record TurnEvent(String agent, String tool) {

    public boolean isTool() {
        return tool != null;
    }
}
