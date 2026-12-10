package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import dev.langchain4j.agentic.planner.AgentInstance;
import io.github.achulaprasanna.agentic.tool.ToolBindingReport;
import java.util.List;

/**
 * The built agent system: the LangChain4j supervisor plus the definitions it was built from.
 *
 * @param supervisor  the LangChain4j supervisor (also an {@link AgentInstance})
 * @param definition  the supervisor's definition
 * @param subAgents   definitions of the sub-agents, in the order they were registered
 * @param recorder    the listener collecting invoked agent names
 * @param toolBinding which tools each specialist's selection matched when the system was built
 */
public record AgenticSystem(
        ConversationalSupervisor supervisor,
        AgentDefinition definition,
        List<AgentDefinition> subAgents,
        InvocationRecorder recorder,
        ToolBindingReport toolBinding) {

    public AgenticSystem {
        subAgents = List.copyOf(subAgents);
    }

    /** Sub-agent names as LangChain4j registered them (read back from the built supervisor, not from our list). */
    public List<String> registeredSubAgentNames() {
        return ((AgentInstance) supervisor).subagents().stream().map(AgentInstance::name).toList();
    }
}
