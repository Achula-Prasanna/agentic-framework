package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.context.SupervisorContextRenderer;
import io.github.achulaprasanna.agentic.definition.AgentDefinition;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.definition.DefinitionSource;
import io.github.achulaprasanna.agentic.definition.DefinitionValidator;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import io.github.achulaprasanna.agentic.tool.ToolAccessPolicy;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import dev.langchain4j.model.TokenCountEstimator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Builds a complete agent graph from the current files: skills, definitions (with prompts), validation, supervisor
 * template check, budget fit check, then the LangChain4j agents. Used at startup and on every hot reload; any
 * problem throws a {@link DefinitionException} listing everything wrong, naming the files.
 */
public class AgenticSystemFactory {

    /** Prompt files the framework itself needs, read on each build so edits are picked up by a reload. */
    public static final String SPECIALIST_CONTEXT_PROMPT = "specialist-context";
    public static final String SUMMARY_PROMPT = "conversation-summary";

    /** What does not change on reload. */
    public record Settings(
            AgenticLimits limits,
            ToolSettings toolSettings,
            EnvelopeSettings envelope,
            MemorySettings memory,
            int contextMaxTokens) {}

    private final DefinitionSource definitions;
    private final Supplier<SkillLibrary> skills;
    private final Supplier<Map<String, CustomAgent>> customAgents;
    private final Supplier<List<ToolAccessPolicy>> toolAccessPolicies;
    private final ModelRegistry models;
    private final ToolCatalog tools;
    private final SupervisorContextRenderer renderer;
    private final TokenCountEstimator estimator;
    private final Clock clock;
    private final Settings settings;

    public AgenticSystemFactory(
            DefinitionSource definitions,
            Supplier<SkillLibrary> skills,
            Supplier<Map<String, CustomAgent>> customAgents,
            Supplier<List<ToolAccessPolicy>> toolAccessPolicies,
            ModelRegistry models,
            ToolCatalog tools,
            SupervisorContextRenderer renderer,
            TokenCountEstimator estimator,
            Clock clock,
            Settings settings) {
        this.definitions = definitions;
        this.skills = skills;
        this.customAgents = customAgents;
        this.toolAccessPolicies = toolAccessPolicies;
        this.models = models;
        this.tools = tools;
        this.renderer = renderer;
        this.estimator = estimator;
        this.clock = clock;
        this.settings = settings;
    }

    /** @param sequence 1 at startup, +1 per successful reload */
    public AgenticSystem build(int sequence) {
        SkillLibrary skillLibrary = skills.get();
        Map<String, CustomAgent> agents = customAgents.get();
        List<AgentDefinition> defs = definitions.load();
        DefinitionValidator.validate(defs, models.profileNames(), agents.keySet(), skillLibrary.names());
        List<String> templateProblems = new ArrayList<>();
        defs.stream()
                .filter(AgentDefinition::isSupervisor)
                .forEach(d -> templateProblems.addAll(renderer.problems(d.systemPrompt(), d.origin())));
        if (!templateProblems.isEmpty()) {
            throw new DefinitionException(templateProblems);
        }
        String specialistContext = prompt(SPECIALIST_CONTEXT_PROMPT);
        String summaryPrompt = prompt(SUMMARY_PROMPT);
        BudgetCheck.check(defs, new BudgetCheck.Inputs(models, tools, settings.toolSettings(), skillLibrary,
                settings.envelope(), settings.contextMaxTokens(), settings.memory().plannerMaxTokens(),
                specialistContext, estimator));
        AgenticSystem system = new AgenticSystemBuilder(
                        models,
                        agents,
                        settings.limits(),
                        tools,
                        settings.toolSettings(),
                        estimator,
                        skillLibrary,
                        settings.envelope(),
                        settings.memory(),
                        new SpecialistContext(specialistContext, clock),
                        toolAccessPolicies.get())
                .build(defs);
        return system.with(skillLibrary, summaryPrompt,
                sequence + "-" + fingerprint(defs, skillLibrary, specialistContext, summaryPrompt));
    }

    /** The source's prompt file, else the framework default ({@code META-INF/agentic/prompts/<name>.md}). */
    private String prompt(String name) {
        return definitions.promptFragment(name).orElseGet(() -> {
            String path = "META-INF/agentic/prompts/" + name + ".md";
            try (var in = AgenticSystemFactory.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    throw new DefinitionException("framework prompt not found: classpath:/" + path);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new DefinitionException("cannot read classpath:/" + path, e);
            }
        });
    }

    /**
     * 8 hex digits over everything a graph is built from: each definition's file hash and resolved prompt, skills and
     * framework prompts. Equal fingerprints mean nothing changed.
     */
    static String fingerprint(List<AgentDefinition> defs, SkillLibrary skills, String... prompts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            defs.stream().sorted(Comparator.comparing(d -> String.valueOf(d.id()))).forEach(d -> {
                update(md, d.id());
                update(md, d.contentHash());
                update(md, d.systemPrompt());
            });
            skills.names().stream().sorted().forEach(n -> skills.skill(n).ifPresent(s -> {
                update(md, s.name());
                update(md, s.description());
                update(md, s.content());
                s.resources().forEach(r -> {
                    update(md, r.relativePath());
                    update(md, r.content());
                });
            }));
            for (String p : prompts) {
                update(md, p);
            }
            return HexFormat.of().formatHex(md.digest()).substring(0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void update(MessageDigest md, String s) {
        md.update(String.valueOf(s).getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
    }
}
