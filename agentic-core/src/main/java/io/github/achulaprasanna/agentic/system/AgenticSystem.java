package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import dev.langchain4j.agentic.planner.AgentInstance;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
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
 * @param skills      the skills this graph was built with
 * @param prompts     the framework's prompt templates loaded with this graph
 * @param version     {@code <sequence>-<hash>}: the reload count and a hash of everything loaded (definitions,
 *                    resolved prompts, skills), reported with every reply
 */
public record AgenticSystem(
        ConversationalSupervisor supervisor,
        AgentDefinition definition,
        List<AgentDefinition> subAgents,
        InvocationRecorder recorder,
        ToolBindingReport toolBinding,
        SkillLibrary skills,
        FrameworkPrompts prompts,
        String version) {

    public AgenticSystem {
        subAgents = List.copyOf(subAgents);
    }

    /** The same graph with its skills, framework prompts and version, set by {@link AgenticSystemFactory}. */
    public AgenticSystem with(SkillLibrary skillLibrary, FrameworkPrompts frameworkPrompts, String graphVersion) {
        return new AgenticSystem(supervisor, definition, subAgents, recorder, toolBinding, skillLibrary,
                frameworkPrompts, graphVersion);
    }

    /** Sub-agent names as LangChain4j registered them (read back from the built supervisor, not from our list). */
    public List<String> registeredSubAgentNames() {
        return ((AgentInstance) supervisor).subagents().stream().map(AgentInstance::name).toList();
    }
}
