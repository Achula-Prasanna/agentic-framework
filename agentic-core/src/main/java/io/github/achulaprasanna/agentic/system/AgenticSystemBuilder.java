package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.planner.AgentArgument;
import dev.langchain4j.agentic.supervisor.SupervisorAgentService;
import dev.langchain4j.agentic.supervisor.SupervisorResponseStrategy;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.response.SpecialistResponse;
import io.github.achulaprasanna.agentic.response.SpecialistResponseGuardrail;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import dev.langchain4j.agentic.agent.ErrorContext;
import dev.langchain4j.agentic.agent.ErrorRecoveryResult;
import dev.langchain4j.guardrail.OutputGuardrailException;
import dev.langchain4j.guardrail.config.OutputGuardrailsConfig;
import io.github.achulaprasanna.agentic.tool.AgentToolProvider;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolBindingReport;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolErrorHandlers;
import io.github.achulaprasanna.agentic.tool.ToolMetadata;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.service.tool.search.simple.SimpleToolSearchStrategy;
import dev.langchain4j.skills.Skills;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger LOG = LoggerFactory.getLogger(AgenticSystemBuilder.class);

    private final ModelRegistry models;
    private final Map<String, CustomAgent> customAgents;
    private final AgenticLimits limits;
    private final ToolCatalog tools;
    private final ToolSettings toolSettings;
    private final TokenCountEstimator tokenEstimator;
    private final SkillLibrary skills;
    private final EnvelopeSettings envelope;

    /**
     * @param customAgents   {@link CustomAgent} beans keyed by bean name
     * @param tools          the tools specialists may select
     * @param tokenEstimator used to measure tool results against their cap
     * @param skills         the skills specialists may list
     * @param envelope       size cap and repair retries of specialist envelopes
     */
    public AgenticSystemBuilder(
            ModelRegistry models,
            Map<String, CustomAgent> customAgents,
            AgenticLimits limits,
            ToolCatalog tools,
            ToolSettings toolSettings,
            TokenCountEstimator tokenEstimator,
            SkillLibrary skills,
            EnvelopeSettings envelope) {
        this.models = models;
        this.customAgents = Map.copyOf(customAgents);
        this.limits = limits;
        this.tools = tools;
        this.toolSettings = toolSettings;
        this.tokenEstimator = tokenEstimator;
        this.skills = skills;
        this.envelope = envelope;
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
                // a specialist whose envelope stayed invalid after its repairs answers status=error, so the
                // supervisor can tell the user instead of the whole turn failing
                .errorHandler(context -> recoverFromInvalidEnvelope(context, recorder))
                .subAgents(subAgents)
                .listener(recorder);
        if (supervisorDef.description() != null) {
            builder.description(supervisorDef.description());
        }
        if (supervisorDef.outputKey() != null) {
            builder.outputKey(supervisorDef.outputKey());
        }
        return new AgenticSystem(builder.build(), supervisorDef, subDefs, recorder, toolBindingReport(subDefs));
    }

    static ErrorRecoveryResult recoverFromInvalidEnvelope(ErrorContext context, InvocationRecorder recorder) {
        for (Throwable t = context.exception(); t != null; t = t.getCause()) {
            if (t instanceof OutputGuardrailException e) {
                LOG.warn("Agent '{}' gave no valid {} after its repairs: {}", context.agentName(),
                        SpecialistResponse.VERSION, e.getMessage());
                SpecialistResponse error = SpecialistResponse.error(
                        "The specialist's answer could not be read, so this part of the request has no answer.");
                Object memoryId = context.agenticScope() == null ? null : context.agenticScope().memoryId();
                recorder.recordResult(memoryId, context.agentName(), error);
                return ErrorRecoveryResult.result(error);
            }
        }
        return ErrorRecoveryResult.throwException();
    }

    /** Logs, and returns for health reporting, which tools each selection matches right now. */
    ToolBindingReport toolBindingReport(List<AgentDefinition> subDefs) {
        Map<String, List<String>> byAgent = new LinkedHashMap<>();
        List<String> empty = new ArrayList<>();
        Set<String> selected = new HashSet<>();
        for (AgentDefinition d : subDefs) {
            if (d.tools() == null) {
                continue;
            }
            List<String> names = tools.select(d.tools()).stream().map(CatalogTool::name).toList();
            byAgent.put(d.id(), names);
            selected.addAll(names);
            if (names.isEmpty()) {
                empty.add(d.origin());
                LOG.warn("{}: the 'tools' selection of agent '{}' matches no tool in the catalog. Check the"
                        + " domains and tags against the tools' metadata ({} / {}).",
                        d.origin(), d.id(), ToolMetadata.DOMAIN, ToolMetadata.TAGS);
            } else {
                LOG.info("Agent '{}' can use tools {}", d.id(), names);
            }
        }
        List<String> unselected = tools.tools().stream()
                .map(CatalogTool::name)
                .filter(n -> !selected.contains(n))
                .sorted()
                .toList();
        if (!unselected.isEmpty()) {
            LOG.warn("Tools {} are not selected by any agent; add a matching '{}' or '{}' to the tool, or a"
                    + " selector to an agent definition.", unselected, ToolMetadata.DOMAIN, ToolMetadata.TAGS);
        }
        return new ToolBindingReport(byAgent, unselected, empty);
    }

    /** LLM specialist from the file alone, via LangChain4j's untyped agent builder (no Java interface per agent). */
    private Object specialist(AgentDefinition d) {
        Skills agentSkills = d.skills().isEmpty() ? null : skills.forAgent(d.skills());
        // progressive disclosure: the prompt lists only each skill's name and description (LangChain4j's format,
        // after the preamble the parser appended); activate_skill returns the instructions when the LLM wants them
        String systemPrompt = agentSkills == null
                ? d.systemPrompt()
                : d.systemPrompt() + "\n\n" + agentSkills.formatAvailableSkills();
        var b = AgenticServices.agentBuilder()
                .name(d.id())
                .description(d.description())
                .chatModel(models.chatModel(d.model()))
                .systemMessage(systemPrompt)
                .userMessage("{{" + TASK_KEY + "}}")
                .inputs(TASK_ARGUMENT)
                // specialist-response-v1: a JSON schema for models declaring structured output, otherwise
                // LangChain4j's format instructions; either way checked and repaired by the guardrail
                .returnType(SpecialistResponse.class)
                .outputGuardrails(new SpecialistResponseGuardrail(envelope.maxTokens(), tokenEstimator))
                // LangChain4j counts the first reply too: 1 + repairs validations in total
                .outputGuardrailsConfig(
                        OutputGuardrailsConfig.builder().maxRetries(envelope.repairRetries() + 1).build());
        if (d.outputKey() != null) {
            b.outputKey(d.outputKey());
        }
        if (d.tools() == null && agentSkills == null) {
            return b.build();
        }
        int maxToolCalls = d.maxToolCalls() != null ? d.maxToolCalls() : toolSettings.maxToolCalls();
        if (d.tools() != null) {
            b.toolProvider(new AgentToolProvider(d.id(), tools, d.tools(), toolSettings, maxToolCalls, tokenEstimator));
            if (d.tools().search()) {
                b.toolSearchStrategy(new SimpleToolSearchStrategy());
            }
        }
        if (agentSkills != null) {
            // activate_skill (and read_skill_resource if a skill has files); not counted against maxToolCalls
            b.toolProvider(agentSkills.toolProvider());
        }
        // every tool problem goes back to the model as structured JSON (see ToolErrorHandlers)
        b.toolExecutionErrorHandler(ToolErrorHandlers.execution())
                .toolArgumentsErrorHandler(ToolErrorHandlers.arguments())
                .hallucinatedToolNameStrategy(ToolErrorHandlers.hallucinatedToolName())
                // backstop only: the data-tool budget is enforced gracefully per call by GuardedToolExecutor, which
                // leaves round trips to read the refusal and answer; each skill may take one round trip to
                // activate. LangChain4j throws past this.
                .maxToolCallingRoundTrips(maxToolCalls + d.skills().size() + 2);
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
