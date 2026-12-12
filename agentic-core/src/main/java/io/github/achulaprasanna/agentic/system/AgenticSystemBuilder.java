package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.planner.AgentArgument;
import dev.langchain4j.agentic.supervisor.SupervisorAgentService;
import dev.langchain4j.agentic.supervisor.SupervisorResponseStrategy;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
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
import io.github.achulaprasanna.agentic.tool.ToolRuntime;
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
    private final ToolRuntime toolRuntime;
    private final ToolCatalog tools;
    private final TokenCountEstimator tokenEstimator;
    private final SkillLibrary skills;
    private final EnvelopeSettings envelope;
    private final MemorySettings memory;
    private final SpecialistContext specialistContext;

    /**
     * @param customAgents      {@link CustomAgent} beans keyed by bean name
     * @param toolRuntime       the tools specialists may use, their limits, access policies and write proposals
     * @param skills            the skills specialists may list
     * @param envelope          size cap and repair retries of specialist envelopes
     * @param memory            the planner memory window
     * @param specialistContext appends the user's date, time zone and locale to specialist prompts
     */
    public AgenticSystemBuilder(
            ModelRegistry models,
            Map<String, CustomAgent> customAgents,
            AgenticLimits limits,
            ToolRuntime toolRuntime,
            SkillLibrary skills,
            EnvelopeSettings envelope,
            MemorySettings memory,
            SpecialistContext specialistContext) {
        this.models = models;
        this.customAgents = Map.copyOf(customAgents);
        this.limits = limits;
        this.toolRuntime = toolRuntime;
        this.tools = toolRuntime.catalog();
        this.tokenEstimator = toolRuntime.estimator();
        this.skills = skills;
        this.envelope = envelope;
        this.memory = memory;
        this.specialistContext = specialistContext;
    }

    private String planRepairPrompt = defaultPlanRepairPrompt();

    /** The {@code plan-repair} prompt (framework default unless a prompt file overrides it). */
    public AgenticSystemBuilder planRepairPrompt(String template) {
        this.planRepairPrompt = template;
        return this;
    }

    static String defaultPlanRepairPrompt() {
        String path = "META-INF/agentic/prompts/" + AgenticSystemFactory.PLAN_REPAIR_PROMPT + ".md";
        try (var in = AgenticSystemBuilder.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("framework prompt not found: classpath:/" + path);
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * The names the supervisor's planner accepts: LangChain4j shows each sub-agent as {@code <name>$<index>} and looks
     * it up by that id or by its name ({@code SupervisorPlanner.findAgentByName}).
     */
    static Set<String> plannerNames(List<AgentDefinition> subDefs) {
        Set<String> names = new java.util.HashSet<>();
        for (int i = 0; i < subDefs.size(); i++) {
            names.add(subDefs.get(i).id());
            names.add(subDefs.get(i).id() + "$" + i);
        }
        return names;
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
                // plans are checked for shape and sent back once if invalid (LangChain4j has no hook for this)
                .chatModel(new PlanCheckingChatModel(models.chatModel(supervisorDef.model()), plannerNames(subDefs),
                        planRepairPrompt))
                // planning scratch for one turn only, cleared when the next turn starts (AgenticAssistant): the
                // conversation reaches the planner through the supervisor context. System message kept first because
                // the planner's system prompt changes every turn
                .chatMemoryProvider(memoryId -> TokenWindowChatMemory.builder()
                        .id(memoryId)
                        .maxTokens(memory.plannerMaxTokens(), tokenEstimator)
                        .alwaysKeepSystemMessageFirst(true)
                        .build())
                // the supervisor definition is a template rendered per turn and passed as @V("supervisorContext")
                // (ConversationalSupervisor); the AgenticScope is per-turn scratch: clear the previous turn's keys
                .beforeCall(scope -> clearTurnKeys(scope, turnKeys(definitions)))
                // SUMMARY = return the 'response' the supervisor writes when it decides it is done, i.e. the
                // supervisor itself writes the final user-facing answer (LAST would return the last sub-agent's).
                .responseStrategy(SupervisorResponseStrategy.SUMMARY)
                .maxAgentsInvocations(limits.maxIterations())
                // a specialist still sent back after all its retries (it never looked its data up) answers
                // status=error, so the supervisor can tell the user instead of the whole turn failing
                .errorHandler(context -> recoverFromInvalidEnvelope(context, recorder))
                .subAgents(subAgents)
                .listener(recorder);
        if (supervisorDef.description() != null) {
            builder.description(supervisorDef.description());
        }
        if (supervisorDef.outputKey() != null) {
            builder.outputKey(supervisorDef.outputKey());
        }
        return new AgenticSystem(builder.build(), supervisorDef, subDefs, recorder, toolBindingReport(subDefs), skills,
                null, null);
    }

    /** {@code task} plus every definition's {@code outputKey}: taken from the definitions, not hard-coded. */
    static List<String> turnKeys(List<AgentDefinition> definitions) {
        List<String> keys = new ArrayList<>();
        keys.add(TASK_KEY);
        definitions.stream().map(AgentDefinition::outputKey).filter(java.util.Objects::nonNull).forEach(keys::add);
        return List.copyOf(keys);
    }

    /** Runs after LangChain4j has written this call's arguments, so request, context and user are kept. */
    static void clearTurnKeys(AgenticScope scope, List<String> keys) {
        keys.forEach(k -> scope.writeState(k, null));
    }

    static ErrorRecoveryResult recoverFromInvalidEnvelope(ErrorContext context, InvocationRecorder recorder) {
        for (Throwable t = context.exception(); t != null; t = t.getCause()) {
            if (t instanceof OutputGuardrailException e) {
                LOG.warn("Agent '{}' gave no usable findings after its retries: {}", context.agentName(),
                        e.getMessage());
                SpecialistResponse error = SpecialistResponse.error(
                        "The specialist gave no findings based on its data, so this part of the request has no answer.");
                Object memoryId = context.agenticScope() == null ? null : context.agenticScope().memoryId();
                recorder.recordResult(memoryId, context.agentName(), error);
                return ErrorRecoveryResult.result(error);
            }
        }
        return ErrorRecoveryResult.throwException();
    }

    /** Logs, and returns for health reporting, which tools each agent's domains reach right now. */
    ToolBindingReport toolBindingReport(List<AgentDefinition> subDefs) {
        Map<String, List<String>> byAgent = new LinkedHashMap<>();
        List<String> empty = new ArrayList<>();
        Set<String> selected = new HashSet<>();
        for (AgentDefinition d : subDefs) {
            if (!d.hasTools()) {
                continue;
            }
            List<String> names = tools.select(d.domains()).stream().map(CatalogTool::name).toList();
            byAgent.put(d.id(), names);
            selected.addAll(names);
            if (names.isEmpty()) {
                empty.add(d.origin());
                LOG.warn("{}: no tool in the catalog has a {} among the domains {} of agent '{}'.",
                        d.origin(), ToolMetadata.DOMAIN_HINT, d.domains(), d.id());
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
            LOG.warn("Tools {} reach no agent: no agent serves one of their domains. Add a {} to the tool, or the"
                    + " domain to an agent's 'domains'.", unselected, ToolMetadata.DOMAIN_HINT);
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
                // no conversation memory: the user's date, time zone and locale are added per call instead
                .systemMessageTransformer(specialistContext)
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
        if (!d.hasTools() && agentSkills == null) {
            return b.build();
        }
        int maxToolCalls = d.maxToolCalls() != null ? d.maxToolCalls() : toolRuntime.settings().maxToolCalls();
        int maxCallsPerCall = 0;
        if (d.hasTools()) {
            AgentToolProvider tools = new AgentToolProvider(d.id(), toolRuntime, java.util.Set.copyOf(d.domains()),
                    maxToolCalls);
            maxCallsPerCall = tools.maxToolCallsPerCall();
            b.toolProvider(tools);
            if (d.toolSearch()) {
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
                // backstop only: the tool budget is enforced gracefully per call (GuardedToolExecutor,
                // ProposingToolExecutor), which leaves round trips to read the refusal and answer; new changes are
                // bounded by the change-set size; each skill may take one round trip to activate. LangChain4j throws
                // past this.
                .maxToolCallingRoundTrips(maxCallsPerCall + d.skills().size() + 2);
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
