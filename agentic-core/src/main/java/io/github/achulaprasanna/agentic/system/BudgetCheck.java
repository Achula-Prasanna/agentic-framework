package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.model.ModelProfile;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import dev.langchain4j.agentic.supervisor.PlannerAgent;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.service.SystemMessage;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Startup check that every agent's worst case fits the context window of the model profile it uses ("fit by
 * arithmetic", ARCHITECTURE §8.5). Only profiles that declare {@code contextWindow} are checked. A failure names the
 * definition file and shows the sum, so the budget to lower is obvious.
 *
 * <p>Supervisor: LangChain4j's planner prompt (measured from its template) + agent cards + supervisor context +
 * planner memory + one envelope + the user's request + the reply. Specialist: its prompt (with skills list and date
 * context) + the task + tool specifications + {@code maxToolCalls} × the tool-result cap + the bodies of its
 * skills + one repair round + the reply.
 */
public final class BudgetCheck {

    private static final Logger LOG = LoggerFactory.getLogger(BudgetCheck.class);
    /** Room for the user's message (supervisor) or the supervisor's task (specialist). */
    static final int REQUEST_RESERVE = 300;
    /** Reply room when a profile declares no {@code maxOutputTokens}. */
    static final int DEFAULT_OUTPUT_RESERVE = 500;
    /** Per agent card: name, argument list and LangChain4j's wording around the description. */
    static final int CARD_OVERHEAD = 25;
    /** Specialist replies the supervisor's memory should hold within one turn. */
    static final int REPLIES_IN_TURN_MEMORY = 3;
    /** Used if the planner template can't be read from LangChain4j (measured: ~370 tokens in 1.24.1-beta34). */
    static final int PLANNER_PROMPT_FALLBACK = 400;

    /** Everything the check needs; built by the Spring configuration. */
    public record Inputs(
            ModelRegistry models,
            ToolCatalog tools,
            ToolSettings toolSettings,
            SkillLibrary skills,
            EnvelopeSettings envelope,
            int contextMaxTokens,
            int plannerMaxTokens,
            String specialistContextTemplate,
            TokenCountEstimator estimator) {}

    private BudgetCheck() {}

    /**
     * Checks every agent against its profile's window. A window overrun is a worst-case <em>estimate</em>, so it is
     * logged as a warning and returned; a reply cap below the envelope cap is a certain misconfiguration (every full
     * envelope would be cut off) and fails.
     *
     * @return the warnings (agents that may not fit), also logged
     * @throws DefinitionException if a specialist's reply cap is below the envelope cap
     */
    public static List<String> check(List<AgentDefinition> definitions, Inputs in) {
        List<String> warnings = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int needed = REPLIES_IN_TURN_MEMORY * in.envelope().maxTokens();
        if (in.plannerMaxTokens() < needed) {
            warnings.add("agentic.memory.planner-max-tokens " + in.plannerMaxTokens() + " holds fewer than "
                    + REPLIES_IN_TURN_MEMORY + " specialist replies of up to " + in.envelope().maxTokens()
                    + " tokens: in a turn with several specialists the first findings can be pushed out before the"
                    + " answer is written. Use at least " + needed + ".");
        }
        TreeSet<String> unchecked = new TreeSet<>();
        for (AgentDefinition d : definitions) {
            if (d.model() == null) {
                continue; // custom agents call no model
            }
            ModelProfile profile = in.models().profile(d.model());
            if (profile.contextWindow() == null) {
                unchecked.add(d.model());
                continue;
            }
            Map<String, Integer> parts = d.isSupervisor() ? supervisor(d, definitions, in) : specialist(d, in);
            int total = parts.values().stream().mapToInt(Integer::intValue).sum();
            if (total > profile.contextWindow()) {
                warnings.add(d.origin() + ": may need up to ~" + total + " tokens but model profile '" + d.model()
                        + "' has contextWindow " + profile.contextWindow() + " (" + describe(parts) + "). "
                        + (d.isSupervisor()
                                ? "Lower agentic.context.max-tokens or agentic.memory.planner-max-tokens, or use a"
                                        + " model with a larger window."
                                : "Lower limits.maxToolCalls or agentic.tools.max-result-tokens, or use a model with"
                                        + " a larger window."));
            } else {
                LOG.info("{} fits model profile '{}': ~{} of {} tokens ({})", d.origin(), d.model(), total,
                        profile.contextWindow(), describe(parts));
            }
            Integer maxOut = profile.maxOutputTokens();
            if (!d.isSupervisor() && maxOut != null && maxOut < in.envelope().maxTokens()) {
                problems.add(d.origin() + ": model profile '" + d.model() + "' has maxOutputTokens " + maxOut
                        + ", below agentic.envelope.max-tokens " + in.envelope().maxTokens()
                        + ": a full envelope could be cut off");
            }
        }
        if (!unchecked.isEmpty()) {
            LOG.info("Model profiles {} declare no contextWindow: agent budgets are not checked against them",
                    unchecked);
        }
        warnings.forEach(w -> LOG.warn("Context budget: {}", w));
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        return List.copyOf(warnings);
    }

    static Map<String, Integer> supervisor(AgentDefinition sup, List<AgentDefinition> definitions, Inputs in) {
        Map<String, Integer> parts = new LinkedHashMap<>();
        parts.put("planner prompt", plannerPromptTokens(in.estimator()));
        parts.put("agent cards", definitions.stream()
                .filter(d -> !d.isSupervisor())
                .mapToInt(d -> tokens(in, d.id() + " " + d.description()) + CARD_OVERHEAD)
                .sum());
        parts.put("context", in.contextMaxTokens());
        parts.put("planner memory", in.plannerMaxTokens());
        parts.put("last envelope", in.envelope().maxTokens());
        parts.put("request", REQUEST_RESERVE);
        parts.put("reply", output(in, sup));
        return parts;
    }

    static Map<String, Integer> specialist(AgentDefinition d, Inputs in) {
        Map<String, Integer> parts = new LinkedHashMap<>();
        String skillsList = d.skills().isEmpty() ? "" : in.skills().forAgent(d.skills()).formatAvailableSkills();
        parts.put("prompt", tokens(in, d.systemPrompt() + skillsList + in.specialistContextTemplate()) + 30);
        parts.put("task", REQUEST_RESERVE);
        if (d.hasTools()) {
            List<CatalogTool> selected = in.tools().select(d.domains());
            parts.put("tool specs", selected.stream()
                    .mapToInt(t -> tokens(in, t.specification().toString()))
                    .sum());
            int maxCalls = d.maxToolCalls() != null ? d.maxToolCalls() : in.toolSettings().maxToolCalls();
            int largest = selected.stream()
                    .mapToInt(t -> t.metadata().maxResultTokens() != null
                            ? t.metadata().maxResultTokens()
                            : in.toolSettings().maxResultTokens())
                    .max()
                    .orElse(0);
            parts.put("tool results " + maxCalls + "x" + largest, maxCalls * largest);
        }
        if (!d.skills().isEmpty()) {
            parts.put("skills", d.skills().stream()
                    .mapToInt(name -> in.skills().skill(name).map(s -> tokens(in, s.content())).orElse(0))
                    .sum());
        }
        if (in.envelope().repairRetries() > 0) {
            parts.put("repair", 2 * in.envelope().maxTokens());
        }
        parts.put("reply", Math.max(output(in, d), in.envelope().maxTokens()));
        return parts;
    }

    private static int output(Inputs in, AgentDefinition d) {
        Integer maxOut = in.models().profile(d.model()).maxOutputTokens();
        return maxOut != null ? maxOut : DEFAULT_OUTPUT_RESERVE;
    }

    /** LangChain4j's fixed planner system prompt, read from {@code PlannerAgent}'s annotation. */
    static int plannerPromptTokens(TokenCountEstimator estimator) {
        for (Method m : PlannerAgent.class.getMethods()) {
            SystemMessage sm = m.getAnnotation(SystemMessage.class);
            if (sm != null) {
                return estimator.estimateTokenCountInText(String.join("\n", sm.value()));
            }
        }
        return PLANNER_PROMPT_FALLBACK;
    }

    private static int tokens(Inputs in, String text) {
        return text == null || text.isEmpty() ? 0 : in.estimator().estimateTokenCountInText(text);
    }

    private static String describe(Map<String, Integer> parts) {
        return parts.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(" + "));
    }
}
