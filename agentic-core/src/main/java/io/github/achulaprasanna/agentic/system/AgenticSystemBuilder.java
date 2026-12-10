package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.planner.AgentArgument;
import dev.langchain4j.agentic.supervisor.SupervisorAgentService;
import dev.langchain4j.agentic.supervisor.SupervisorResponseStrategy;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Turns validated {@link AgentDefinition}s into LangChain4j agents. Contains no routing logic: it only builds the
 * agents and hands them, with their descriptions, to LangChain4j's supervisor, whose LLM decides what to call.
 */
public class AgenticSystemBuilder {

    /** The one argument every sub-agent takes; the supervisor LLM fills it with the instruction for that agent. */
    public static final String TASK_KEY = "task";

    static final AgentArgument TASK_ARGUMENT = new AgentArgument(String.class, TASK_KEY)
            .withDescription("the self-contained question or instruction for this agent, "
                    + "including any context from the conversation it needs");

    private final ModelRegistry models;
    private final Map<String, CustomAgent> customAgents;
    private final AgenticLimits limits;

    /** @param customAgents {@link CustomAgent} beans keyed by bean name */
    public AgenticSystemBuilder(ModelRegistry models, Map<String, CustomAgent> customAgents, AgenticLimits limits) {
        this.models = models;
        this.customAgents = Map.copyOf(customAgents);
        this.limits = limits;
    }

    /** @param definitions already validated by {@code DefinitionValidator} */
    public AgenticSystem build(List<AgentDefinition> definitions) {
        AgentDefinition supervisorDef = definitions.stream()
                .filter(AgentDefinition::isSupervisor)
                .findFirst()
                .orElseThrow(() -> new DefinitionException("no supervisor definition"));

        List<AgentDefinition> subDefs = new ArrayList<>();
        List<Object> subAgents = new ArrayList<>();
        for (AgentDefinition d : definitions) {
            if (d.isSupervisor()) {
                continue;
            }
            subDefs.add(d);
            subAgents.add(switch (d.type()) {
                case SPECIALIST -> specialist(d);
                case CUSTOM -> custom(d);
                case SUPERVISOR -> throw new IllegalStateException("unreachable");
            });
        }

        InvocationRecorder recorder = new InvocationRecorder(supervisorDef.id());
        SupervisorAgentService<ConversationalSupervisor> builder = AgenticServices
                .supervisorBuilder(ConversationalSupervisor.class)
                .name(supervisorDef.id())
                .chatModel(models.chatModel(supervisorDef.model()))
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.builder()
                        .id(memoryId)
                        .maxMessages(limits.memoryMaxMessages())
                        .build())
                // LangChain4j's supervisor system prompt is fixed (PlannerAgent); the file body is appended to it
                // as the "supervisor context" -- the only prompt hook the 1.24.1-beta34 builder offers.
                .supervisorContext(supervisorDef.systemPrompt())
                // SUMMARY = return the 'response' the supervisor writes when it decides it is done, i.e. the
                // supervisor itself writes the final user-facing answer (LAST would return the last sub-agent's).
                .responseStrategy(SupervisorResponseStrategy.SUMMARY)
                .maxAgentsInvocations(limits.maxIterations())
                .subAgents(subAgents)
                .listener(recorder);
        if (supervisorDef.description() != null) {
            builder.description(supervisorDef.description());
        }
        if (supervisorDef.outputKey() != null) {
            builder.outputKey(supervisorDef.outputKey());
        }
        return new AgenticSystem(builder.build(), supervisorDef, subDefs, recorder);
    }

    /** LLM specialist from the file alone, via LangChain4j's untyped agent builder (no Java interface per agent). */
    private Object specialist(AgentDefinition d) {
        var b = AgenticServices.agentBuilder()
                .name(d.id())
                .description(d.description())
                .chatModel(models.chatModel(d.model()))
                .systemMessage(d.systemPrompt())
                .userMessage("{{" + TASK_KEY + "}}")
                .inputs(TASK_ARGUMENT)
                .returnType(String.class);
        if (d.outputKey() != null) {
            b.outputKey(d.outputKey());
        }
        return b.build();
    }

    /** Java agent bean wrapped with LangChain4j's non-AI agent builder; name/description come from the file. */
    private Object custom(AgentDefinition d) {
        CustomAgent handler = customAgents.get(d.handler());
        if (handler == null) {
            throw new DefinitionException(d.origin() + ": handler bean '" + d.handler() + "' not found");
        }
        var b = AgenticServices.nonAiAgentBuilder(
                        scope -> handler.handle(scope.readState(TASK_KEY, ""), scope))
                .name(d.id())
                .description(d.description())
                .inputs(TASK_ARGUMENT)
                .outputType(Object.class);
        if (d.outputKey() != null) {
            b.outputKey(d.outputKey());
        }
        return b.build();
    }
}
