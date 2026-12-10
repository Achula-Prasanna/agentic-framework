package io.github.achulaprasanna.agentic.spring;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.definition.ClasspathDefinitionSource;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.definition.DefinitionSource;
import io.github.achulaprasanna.agentic.definition.DefinitionValidator;
import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemBuilder;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import io.github.achulaprasanna.agentic.system.CustomAgent;
import io.github.achulaprasanna.agentic.model.ModelProfiles;
import io.github.achulaprasanna.agentic.model.ModelProvider;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.context.BuiltInContextContributors;
import io.github.achulaprasanna.agentic.context.ContextBudget;
import io.github.achulaprasanna.agentic.context.ContextContributor;
import io.github.achulaprasanna.agentic.context.SupervisorContextRenderer;
import io.github.achulaprasanna.agentic.memory.ConversationHistoryTools;
import io.github.achulaprasanna.agentic.memory.ConversationSummarizer;
import io.github.achulaprasanna.agentic.memory.ConversationTranscript;
import io.github.achulaprasanna.agentic.memory.InMemoryConversationTranscript;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.system.BudgetCheck;
import io.github.achulaprasanna.agentic.system.SpecialistContext;
import java.time.Clock;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import io.github.achulaprasanna.agentic.tool.BeanToolSource;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import io.github.achulaprasanna.agentic.tool.ToolSource;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

/**
 * Plain Spring 7 configuration of the framework. Import it into a host context, or use
 * {@link EnableAgenticFramework}. Properties (all optional) are read from the {@code Environment}, with defaults;
 * {@code classpath:agentic.properties} is loaded if present.
 *
 * <pre>
 * agentic.definitions.location = classpath:/agents/
 * agentic.prompts.location     = classpath:/prompts/
 * agentic.models.location      = classpath:/models.yaml
 * agentic.limits.max-iterations = 6
 * agentic.limits.timeout        = 120s
 * agentic.context.max-tokens    = 3000
 * agentic.memory.recent-turns   = 6
 * agentic.memory.summary-max-tokens = 400
 * agentic.memory.planner-max-tokens = 2000
 * agentic.memory.summary-model  = default
 * agentic.tools.max-result-tokens = 2000
 * agentic.tools.max-calls        = 5
 * agentic.skills.location        = classpath:/skills/
 * agentic.envelope.max-tokens    = 800
 * agentic.envelope.repair-retries = 2
 * </pre>
 *
 * A host can replace a bean (e.g. {@code agentDefinitionSource}) by defining one with the same name; plain Spring
 * contexts allow bean-definition overriding by default.
 */
@Configuration(proxyBeanMethods = false)
@PropertySource(value = "classpath:agentic.properties", ignoreResourceNotFound = true)
public class AgenticFrameworkConfiguration {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AgenticFrameworkConfiguration.class);

    @Bean
    public AgenticLimits agenticLimits(Environment env) {
        AgenticLimits d = AgenticLimits.DEFAULTS;
        return new AgenticLimits(
                env.getProperty("agentic.limits.max-iterations", Integer.class, d.maxIterations()),
                parseDuration(env.getProperty("agentic.limits.timeout"), d.timeout()));
    }

    @Bean
    public MemorySettings agenticMemorySettings(Environment env) {
        MemorySettings d = MemorySettings.DEFAULTS;
        if (env.containsProperty("agentic.memory.max-messages")) {
            LOG.warn("agentic.memory.max-messages is no longer used: the planner memory is a token window"
                    + " (agentic.memory.planner-max-tokens)");
        }
        return new MemorySettings(
                env.getProperty("agentic.memory.recent-turns", Integer.class, d.recentTurns()),
                env.getProperty("agentic.memory.summary-max-tokens", Integer.class, d.summaryMaxTokens()),
                env.getProperty("agentic.memory.planner-max-tokens", Integer.class, d.plannerMaxTokens()));
    }

    /** Time source for "today" in contexts and turn timestamps; a host or a test may replace it. */
    @Bean
    public Clock agenticClock() {
        return Clock.systemUTC();
    }

    /** Phase 2 keeps transcripts in memory; Phase 4 adds persistent implementations. */
    @Bean
    public ConversationTranscript agenticConversationTranscript() {
        return new InMemoryConversationTranscript();
    }

    /**
     * Recall tools over the current conversation ({@code conversation_search}, {@code conversation_get_turns}), tagged
     * {@code abc.domain: conversation} for the {@code conversation-history} agent.
     */
    @Bean
    public ConversationHistoryTools agenticConversationHistoryTools(
            ConversationTranscript agenticConversationTranscript) {
        return new ConversationHistoryTools(agenticConversationTranscript);
    }

    /** The built-in context blocks plus every {@link ContextContributor} bean of the host. */
    @Bean
    public SupervisorContextRenderer agenticSupervisorContextRenderer(ListableBeanFactory beanFactory) {
        List<ContextContributor> contributors = new ArrayList<>(BuiltInContextContributors.all());
        contributors.addAll(beanFactory.getBeansOfType(ContextContributor.class).values());
        return new SupervisorContextRenderer(contributors);
    }

    /** {@code agentic.context.max-tokens} (3000): the size cap of the rendered supervisor context. */
    @Bean
    public ContextBudget agenticContextBudget(
            Environment env,
            SupervisorContextRenderer agenticSupervisorContextRenderer,
            TokenCountEstimator agenticTokenCountEstimator,
            MemorySettings agenticMemorySettings) {
        return new ContextBudget(agenticSupervisorContextRenderer, agenticTokenCountEstimator,
                env.getProperty("agentic.context.max-tokens", Integer.class, 3000),
                agenticMemorySettings.summaryMaxTokens());
    }

    @Bean
    public ConversationSummarizer agenticConversationSummarizer(
            Environment env,
            ModelRegistry agenticModelRegistry,
            DefinitionSource agentDefinitionSource,
            MemorySettings agenticMemorySettings,
            TokenCountEstimator agenticTokenCountEstimator) {
        String profile = env.getProperty("agentic.memory.summary-model", "default");
        if (!agenticModelRegistry.profileNames().contains(profile)) {
            throw new DefinitionException("agentic.memory.summary-model: unknown model profile '" + profile
                    + "' (known: " + agenticModelRegistry.profileNames() + ")");
        }
        return new ConversationSummarizer(
                agenticModelRegistry.chatModel(profile),
                prompt(agentDefinitionSource, "conversation-summary"),
                agenticMemorySettings,
                agenticTokenCountEstimator);
    }

    @Bean
    public DefinitionSource agentDefinitionSource(Environment env) {
        return new ClasspathDefinitionSource(
                env.getProperty("agentic.definitions.location", "classpath:/agents/"),
                env.getProperty("agentic.prompts.location", "classpath:/prompts/"));
    }

    @Bean
    public ModelRegistry agenticModelRegistry(
            Environment env,
            ResourceLoader resourceLoader,
            ListableBeanFactory beanFactory,
            TokenCountEstimator agenticTokenCountEstimator) {
        String location = env.getProperty("agentic.models.location", "classpath:/models.yaml");
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new DefinitionException(location + ": model profiles file not found");
        }
        String yaml;
        try {
            yaml = resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DefinitionException(location + ": cannot read", e);
        }
        var profiles = ModelProfiles.parse(
                yaml,
                location,
                value -> {
                    try {
                        return env.resolveRequiredPlaceholders(value);
                    } catch (IllegalArgumentException e) {
                        throw new DefinitionException(location + ": " + e.getMessage(), e);
                    }
                },
                System::getenv); // API keys: environment variables only
        return new ModelRegistry(profiles, modelProviders(beanFactory, resourceLoader.getClassLoader()),
                agenticTokenCountEstimator);
    }

    @Bean
    public ToolSettings agenticToolSettings(Environment env) {
        ToolSettings d = ToolSettings.DEFAULTS;
        return new ToolSettings(
                env.getProperty("agentic.tools.max-result-tokens", Integer.class, d.maxResultTokens()),
                env.getProperty("agentic.tools.max-calls", Integer.class, d.maxToolCalls()));
    }

    /**
     * Measures tool results against their cap. o200k (GPT-4o's tokenizer) is exact for OpenAI models and a close
     * enough estimate for others; a host can replace this bean with a model-specific estimator.
     */
    @Bean
    public TokenCountEstimator agenticTokenCountEstimator() {
        return new OpenAiTokenCountEstimator("gpt-4o");
    }

    /**
     * Every tool agents may select: {@code @Tool} methods of Spring beans, plus any {@link ToolSource} beans the
     * host registers.
     */
    @Bean
    public ToolCatalog agenticToolCatalog(ListableBeanFactory beanFactory) {
        List<ToolSource> sources = new ArrayList<>();
        sources.add(new BeanToolSource(beanFactory));
        sources.addAll(beanFactory.getBeansOfType(ToolSource.class).values());
        return new ToolCatalog(sources);
    }

    @Bean
    public EnvelopeSettings agenticEnvelopeSettings(Environment env) {
        EnvelopeSettings d = EnvelopeSettings.DEFAULTS;
        return new EnvelopeSettings(
                env.getProperty("agentic.envelope.max-tokens", Integer.class, d.maxTokens()),
                env.getProperty("agentic.envelope.repair-retries", Integer.class, d.repairRetries()));
    }

    /** Skills ({@code <name>/SKILL.md}) that specialists may list; none if the location doesn't exist. */
    @Bean
    public SkillLibrary agenticSkillLibrary(Environment env, ResourceLoader resourceLoader) {
        return SkillLibrary.load(env.getProperty("agentic.skills.location", "classpath:/skills/"),
                resourceLoader.getClassLoader());
    }

    @Bean
    public AgenticSystem agenticSystem(
            DefinitionSource agentDefinitionSource,
            ModelRegistry agenticModelRegistry,
            ListableBeanFactory beanFactory,
            AgenticLimits agenticLimits,
            ToolCatalog agenticToolCatalog,
            ToolSettings agenticToolSettings,
            TokenCountEstimator agenticTokenCountEstimator,
            SkillLibrary agenticSkillLibrary,
            EnvelopeSettings agenticEnvelopeSettings,
            MemorySettings agenticMemorySettings,
            SupervisorContextRenderer agenticSupervisorContextRenderer,
            ContextBudget agenticContextBudget,
            Clock agenticClock) {
        Map<String, CustomAgent> customAgents = beanFactory.getBeansOfType(CustomAgent.class);
        var definitions = agentDefinitionSource.load();
        DefinitionValidator.validate(definitions, agenticModelRegistry.profileNames(), customAgents.keySet(),
                agenticSkillLibrary.names());
        List<String> templateProblems = new ArrayList<>();
        definitions.stream()
                .filter(d -> d.isSupervisor())
                .forEach(d -> templateProblems.addAll(
                        agenticSupervisorContextRenderer.problems(d.systemPrompt(), d.origin())));
        if (!templateProblems.isEmpty()) {
            throw new DefinitionException(templateProblems);
        }
        String specialistContextTemplate = prompt(agentDefinitionSource, "specialist-context");
        BudgetCheck.check(definitions, new BudgetCheck.Inputs(agenticModelRegistry, agenticToolCatalog,
                agenticToolSettings, agenticSkillLibrary, agenticEnvelopeSettings, agenticContextBudget.maxTokens(),
                agenticMemorySettings.plannerMaxTokens(), specialistContextTemplate, agenticTokenCountEstimator));
        return new AgenticSystemBuilder(
                        agenticModelRegistry,
                        customAgents,
                        agenticLimits,
                        agenticToolCatalog,
                        agenticToolSettings,
                        agenticTokenCountEstimator,
                        agenticSkillLibrary,
                        agenticEnvelopeSettings,
                        agenticMemorySettings,
                        new SpecialistContext(specialistContextTemplate, agenticClock))
                .build(definitions);
    }

    @Bean(destroyMethod = "close")
    public AgenticAssistant agenticAssistant(
            AgenticSystem agenticSystem,
            AgenticLimits agenticLimits,
            ConversationTranscript agenticConversationTranscript,
            ContextBudget agenticContextBudget,
            ConversationSummarizer agenticConversationSummarizer,
            Clock agenticClock) {
        return new AgenticAssistant(agenticSystem, agenticLimits, agenticConversationTranscript,
                agenticContextBudget, agenticConversationSummarizer, agenticClock);
    }

    /** A prompt file of the host, else the framework's default ({@code META-INF/agentic/prompts/<name>.md}). */
    static String prompt(DefinitionSource source, String name) {
        return source.promptFragment(name).orElseGet(() -> {
            String path = "META-INF/agentic/prompts/" + name + ".md";
            try (var in = AgenticFrameworkConfiguration.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    throw new DefinitionException("framework prompt not found: classpath:/" + path);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new DefinitionException("cannot read classpath:/" + path, e);
            }
        });
    }

    /** Spring beans first, then ServiceLoader entries whose class is not already registered as a bean. */
    static List<ModelProvider> modelProviders(ListableBeanFactory beanFactory, ClassLoader classLoader) {
        Map<Class<?>, ModelProvider> byClass = new LinkedHashMap<>();
        beanFactory.getBeansOfType(ModelProvider.class).values().forEach(p -> byClass.putIfAbsent(p.getClass(), p));
        ServiceLoader.load(ModelProvider.class, classLoader).forEach(p -> byClass.putIfAbsent(p.getClass(), p));
        return new ArrayList<>(byClass.values());
    }

    private static Duration parseDuration(String value, Duration fallback) {
        Duration d = ModelProfiles.duration(value, "agentic.limits.timeout");
        return d == null ? fallback : d;
    }
}
