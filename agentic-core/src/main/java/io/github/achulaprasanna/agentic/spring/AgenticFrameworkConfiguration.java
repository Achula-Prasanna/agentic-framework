package io.github.achulaprasanna.agentic.spring;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.definition.ClasspathDefinitionSource;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.definition.DefinitionSource;
import io.github.achulaprasanna.agentic.definition.CompositeDefinitionSource;
import io.github.achulaprasanna.agentic.definition.FileSystemDefinitionSource;
import io.github.achulaprasanna.agentic.definition.PromptFragments;
import io.github.achulaprasanna.agentic.system.AgenticSystemFactory;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import io.github.achulaprasanna.agentic.system.DefinitionWatcher;
import io.github.achulaprasanna.agentic.system.HotReload;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import io.github.achulaprasanna.agentic.system.CustomAgent;
import io.github.achulaprasanna.agentic.model.ModelProfiles;
import io.github.achulaprasanna.agentic.model.ModelProvider;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.action.ActionPreconditions;
import io.github.achulaprasanna.agentic.action.ActionService;
import io.github.achulaprasanna.agentic.action.ActionSettings;
import io.github.achulaprasanna.agentic.action.AuditStore;
import io.github.achulaprasanna.agentic.action.InMemoryAuditStore;
import io.github.achulaprasanna.agentic.action.InMemoryPendingActionStore;
import io.github.achulaprasanna.agentic.action.PendingActionStore;
import io.github.achulaprasanna.agentic.context.BuiltInContextContributors;
import io.github.achulaprasanna.agentic.execution.ExecutionSettings;
import io.github.achulaprasanna.agentic.context.ContextBudget;
import io.github.achulaprasanna.agentic.context.ContextContributor;
import io.github.achulaprasanna.agentic.context.SupervisorContextRenderer;
import io.github.achulaprasanna.agentic.memory.ConversationHistoryTools;
import io.github.achulaprasanna.agentic.memory.ConversationSummarizer;
import io.github.achulaprasanna.agentic.memory.ConversationTranscript;
import io.github.achulaprasanna.agentic.memory.InMemoryConversationTranscript;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import java.time.Clock;
import io.github.achulaprasanna.agentic.skill.SkillLibrary;
import io.github.achulaprasanna.agentic.tool.BeanToolSource;
import io.github.achulaprasanna.agentic.tool.ObjectToolSource;
import io.github.achulaprasanna.agentic.tool.ToolAccessPolicy;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolRuntime;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import io.github.achulaprasanna.agentic.tool.ToolSource;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.task.TaskDecorator;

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
 * agentic.limits.timeout        = 120s     (per turn; a longer turn is cancelled)
 * agentic.limits.plan-repairs   = 1        (an invalid supervisor plan is sent back this often, then the turn fails)
 * agentic.execution.max-concurrent-turns          = 32
 * agentic.execution.max-concurrent-turns-per-user = 3
 * agentic.execution.max-concurrent-summaries      = 2
 * agentic.actions.ttl            = 30m      (how long a proposed change can be confirmed)
 * agentic.actions.context-actions = 3       (latest actions shown to the supervisor)
 * agentic.context.max-tokens    = 3000
 * agentic.memory.recent-turns   = 6
 * agentic.memory.summary-max-tokens = 400
 * agentic.memory.planner-max-tokens = 2000
 * agentic.memory.summary-model  = default
 * agentic.memory.idle-timeout   = 2h       (0 = keep until AgenticAssistant.endConversation)
 * agentic.memory.summary-wait   = 10s      (how long a turn waits for the previous turn's summary)
 * agentic.tools.max-result-tokens = 2000
 * agentic.tools.max-calls        = 5
 * agentic.tools.scan-beans       = true     (false: only the framework's tools and ToolSource beans)
 * agentic.skills.location        = classpath:/skills/
 * agentic.envelope.max-tokens    = 800
 * agentic.envelope.repair-retries = 2
 * agentic.definitions.directory  = (none)   folder with agents/, prompts/, skills/ that override the classpath
 * agentic.reload.enabled         = true     watch that folder and hot-reload (set false in production if unwanted)
 * agentic.reload.debounce        = 500ms
 * </pre>
 *
 * Optional host bean: a Spring {@code TaskDecorator} named {@code agenticTaskDecorator}, applied to every task the
 * framework runs on its own threads (to carry security context, MDC, tenant, ...).
 *
 * <p>All beans have framework types, so adding the framework never adds a second bean of a type the host injects.
 * A host can replace a bean (e.g. {@code agentDefinitionSource}) by defining one with the same name; plain Spring
 * contexts allow bean-definition overriding by default.
 */
@Configuration(proxyBeanMethods = false)
@PropertySource(value = "classpath:agentic.properties", ignoreResourceNotFound = true)
public class AgenticFrameworkConfiguration {

    /** Bean name of the optional {@link TaskDecorator} applied to every task the framework runs on its own threads. */
    public static final String TASK_DECORATOR = "agenticTaskDecorator";

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AgenticFrameworkConfiguration.class);

    @Bean
    public AgenticLimits agenticLimits(Environment env) {
        AgenticLimits d = AgenticLimits.DEFAULTS;
        return new AgenticLimits(
                env.getProperty("agentic.limits.max-iterations", Integer.class, d.maxIterations()),
                parseDuration(env.getProperty("agentic.limits.timeout"), d.timeout()),
                env.getProperty("agentic.limits.plan-repairs", Integer.class, d.planRepairs()));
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
                env.getProperty("agentic.memory.planner-max-tokens", Integer.class, d.plannerMaxTokens()),
                env.containsProperty("agentic.memory.idle-timeout")
                        ? ModelProfiles.duration(env.getProperty("agentic.memory.idle-timeout"),
                                "agentic.memory.idle-timeout")
                        : d.idleTimeout(),
                env.containsProperty("agentic.memory.summary-wait")
                        ? ModelProfiles.duration(env.getProperty("agentic.memory.summary-wait"),
                                "agentic.memory.summary-wait")
                        : d.summaryWait());
    }

    /**
     * The framework's clock and token counter, as one framework-typed bean (see {@link AgenticRuntime}). o200k (GPT-4o's
     * tokenizer) is exact for OpenAI models and a close enough estimate for others.
     */
    @Bean
    public AgenticRuntime agenticRuntime() {
        return new AgenticRuntime(Clock.systemUTC(), new OpenAiTokenCountEstimator("gpt-4o"));
    }

    /** Phase 2 keeps transcripts in memory; Phase 4 adds persistent implementations. */
    @Bean
    public ConversationTranscript agenticConversationTranscript() {
        return new InMemoryConversationTranscript();
    }

    /**
     * Recall tools over the current conversation ({@code conversation_search}, {@code conversation_get_turns}), tagged
     * {@code domainHint: conversation} for the {@code conversation-history} agent.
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
            AgenticRuntime agenticRuntime,
            MemorySettings agenticMemorySettings) {
        return new ContextBudget(agenticSupervisorContextRenderer, agenticRuntime.tokenCountEstimator(),
                env.getProperty("agentic.context.max-tokens", Integer.class, 3000),
                agenticMemorySettings.summaryMaxTokens());
    }

    @Bean
    public ConversationSummarizer agenticConversationSummarizer(
            Environment env,
            ModelRegistry agenticModelRegistry,
            MemorySettings agenticMemorySettings,
            AgenticRuntime agenticRuntime) {
        String profile = env.getProperty("agentic.memory.summary-model", "default");
        if (!agenticModelRegistry.profileNames().contains(profile)) {
            throw new DefinitionException("agentic.memory.summary-model: unknown model profile '" + profile
                    + "' (known: " + agenticModelRegistry.profileNames() + ")");
        }
        return new ConversationSummarizer(
                agenticModelRegistry.chatModel(profile), agenticMemorySettings, agenticRuntime.tokenCountEstimator());
    }

    /**
     * Classpath definitions, overridden by id by the files in {@code agentic.definitions.directory}/agents if that is
     * set. Prompt fragments are looked up in the directory's {@code prompts/} first, then on the classpath.
     */
    @Bean
    public DefinitionSource agentDefinitionSource(Environment env) {
        Path directory = overrideDirectory(env);
        PromptFragments fragments = PromptFragments.of(
                directory == null ? null : directory.resolve("prompts"),
                env.getProperty("agentic.prompts.location", "classpath:/prompts/"));
        DefinitionSource classpath = new ClasspathDefinitionSource(new PathMatchingResourcePatternResolver(),
                env.getProperty("agentic.definitions.location", "classpath:/agents/"), fragments);
        if (directory == null) {
            return classpath;
        }
        return new CompositeDefinitionSource(
                List.of(classpath, new FileSystemDefinitionSource(directory.resolve("agents"), fragments)));
    }

    static Path overrideDirectory(Environment env) {
        String dir = env.getProperty("agentic.definitions.directory");
        return dir == null || dir.isBlank() ? null : Path.of(dir.strip()).toAbsolutePath().normalize();
    }

    @Bean
    public ModelRegistry agenticModelRegistry(
            Environment env,
            ResourceLoader resourceLoader,
            ListableBeanFactory beanFactory,
            AgenticRuntime agenticRuntime) {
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
                agenticRuntime.tokenCountEstimator());
    }

    @Bean
    public ToolSettings agenticToolSettings(Environment env) {
        ToolSettings d = ToolSettings.DEFAULTS;
        return new ToolSettings(
                env.getProperty("agentic.tools.max-result-tokens", Integer.class, d.maxResultTokens()),
                env.getProperty("agentic.tools.max-calls", Integer.class, d.maxToolCalls()));
    }


    /**
     * Every tool agents may select: the framework's own tools, {@code @Tool} methods of Spring beans (unless
     * {@code agentic.tools.scan-beans=false}), plus any {@link ToolSource} beans the host registers.
     */
    @Bean
    public ToolCatalog agenticToolCatalog(
            Environment env,
            ListableBeanFactory beanFactory,
            ConversationHistoryTools agenticConversationHistoryTools) {
        List<ToolSource> sources = new ArrayList<>();
        // the framework's own tools, whatever the scan setting
        sources.add(new ObjectToolSource("agentic-framework", List.of(agenticConversationHistoryTools)));
        if (env.getProperty("agentic.tools.scan-beans", Boolean.class, true)) {
            sources.add(new BeanToolSource(beanFactory, Set.of("agenticConversationHistoryTools")));
        } else {
            LOG.info("agentic.tools.scan-beans=false: @Tool beans are not scanned; tools come from ToolSource beans");
        }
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

    /** Pending actions (human in the loop); in memory until Phase 4 adds persistent stores. */
    @Bean
    public PendingActionStore agenticPendingActionStore() {
        return new InMemoryPendingActionStore();
    }

    /** The audit trail of actions; in memory (and logged) until Phase 4 adds persistent stores. */
    @Bean
    public AuditStore agenticAuditStore() {
        return new InMemoryAuditStore();
    }

    @Bean
    public ActionSettings agenticActionSettings(Environment env) {
        ActionSettings d = ActionSettings.DEFAULTS;
        String ttl = env.getProperty("agentic.actions.ttl");
        return new ActionSettings(
                ttl == null ? d.ttl() : ModelProfiles.duration(ttl, "agentic.actions.ttl"),
                env.getProperty("agentic.actions.context-actions", Integer.class, d.contextActions()));
    }

    /**
     * Human in the loop: tools that change data are proposed by agents and executed here, after the user confirms.
     * The host's {@link ActionPreconditions} and {@link ToolAccessPolicy} beans are used.
     */
    @Bean
    public ActionService agenticActionService(
            ToolCatalog agenticToolCatalog,
            PendingActionStore agenticPendingActionStore,
            AuditStore agenticAuditStore,
            ActionSettings agenticActionSettings,
            AgenticRuntime agenticRuntime,
            ListableBeanFactory beanFactory) {
        return new ActionService(agenticToolCatalog, agenticPendingActionStore, agenticAuditStore,
                () -> beanFactory.getBeanProvider(ActionPreconditions.class).orderedStream().toList(),
                () -> beanFactory.getBeanProvider(ToolAccessPolicy.class).orderedStream().toList(),
                agenticRuntime.clock(), agenticActionSettings);
    }

    /** Everything specialists' tools need at run time (see {@link ToolRuntime}). */
    @Bean
    public ToolRuntime agenticToolRuntime(
            ToolCatalog agenticToolCatalog,
            ToolSettings agenticToolSettings,
            AgenticRuntime agenticRuntime,
            ActionService agenticActionService,
            ListableBeanFactory beanFactory) {
        return new ToolRuntime(agenticToolCatalog, agenticToolSettings, agenticRuntime.tokenCountEstimator(),
                () -> beanFactory.getBeanProvider(ToolAccessPolicy.class).orderedStream().toList(),
                agenticActionService);
    }

    /**
     * The current agent graph, rebuilt on reload. Skills come from {@code agentic.skills.location}, overridden by name
     * by {@code agentic.definitions.directory}/skills.
     */
    @Bean
    public AgenticSystemHolder agenticSystemHolder(
            Environment env,
            ResourceLoader resourceLoader,
            DefinitionSource agentDefinitionSource,
            ModelRegistry agenticModelRegistry,
            ListableBeanFactory beanFactory,
            AgenticLimits agenticLimits,
            ToolRuntime agenticToolRuntime,
            AgenticRuntime agenticRuntime,
            EnvelopeSettings agenticEnvelopeSettings,
            MemorySettings agenticMemorySettings,
            SupervisorContextRenderer agenticSupervisorContextRenderer,
            ContextBudget agenticContextBudget) {
        List<String> skillLocations = new ArrayList<>();
        skillLocations.add(env.getProperty("agentic.skills.location", "classpath:/skills/"));
        Path directory = overrideDirectory(env);
        if (directory != null) {
            skillLocations.add(directory.resolve("skills").toString());
        }
        ClassLoader classLoader = resourceLoader.getClassLoader();
        var factory = new AgenticSystemFactory(
                agentDefinitionSource,
                () -> SkillLibrary.load(skillLocations, classLoader),
                () -> beanFactory.getBeansOfType(CustomAgent.class),
                agenticModelRegistry,
                agenticToolRuntime,
                agenticSupervisorContextRenderer,
                agenticRuntime.clock(),
                new AgenticSystemFactory.Settings(agenticLimits, agenticEnvelopeSettings, agenticMemorySettings,
                        agenticContextBudget.maxTokens()));
        return new AgenticSystemHolder(factory);
    }

    /**
     * Hot reload: watches {@code agentic.definitions.directory} when it is set and {@code agentic.reload.enabled} is
     * not {@code false}; otherwise {@link HotReload#off()}, so hosts can always inject it.
     */
    @Bean(destroyMethod = "close")
    public HotReload agenticHotReload(Environment env, AgenticSystemHolder agenticSystemHolder) throws IOException {
        Path directory = overrideDirectory(env);
        boolean enabled = env.getProperty("agentic.reload.enabled", Boolean.class, true);
        if (directory == null || !enabled) {
            if (directory != null) {
                LOG.info("Hot reload is off (agentic.reload.enabled=false); changes in {} need a restart", directory);
            }
            return HotReload.off();
        }
        if (!Files.isDirectory(directory)) {
            LOG.warn("agentic.definitions.directory {} does not exist: nothing to watch", directory);
            return HotReload.off();
        }
        Duration debounce = ModelProfiles.duration(env.getProperty("agentic.reload.debounce", "500ms"),
                "agentic.reload.debounce");
        return HotReload.watching(new DefinitionWatcher(directory, debounce, agenticSystemHolder::reload));
    }

    @Bean(destroyMethod = "close")
    public AgenticAssistant agenticAssistant(
            AgenticSystemHolder agenticSystemHolder,
            AgenticLimits agenticLimits,
            ConversationTranscript agenticConversationTranscript,
            ContextBudget agenticContextBudget,
            ConversationSummarizer agenticConversationSummarizer,
            MemorySettings agenticMemorySettings,
            AgenticRuntime agenticRuntime,
            ExecutionSettings agenticExecutionSettings,
            ActionService agenticActionService,
            ListableBeanFactory beanFactory) {
        return new AgenticAssistant(agenticSystemHolder, agenticLimits, agenticConversationTranscript,
                agenticContextBudget, agenticConversationSummarizer, agenticRuntime.clock(),
                agenticMemorySettings, taskDecorator(beanFactory), agenticExecutionSettings,
                agenticActionService);
    }

    /** Limits on concurrent turns (rejected at once when reached) and background summaries. */
    @Bean
    public ExecutionSettings agenticExecutionSettings(Environment env) {
        ExecutionSettings d = ExecutionSettings.DEFAULTS;
        return new ExecutionSettings(
                env.getProperty("agentic.execution.max-concurrent-turns", Integer.class, d.maxConcurrentTurns()),
                env.getProperty("agentic.execution.max-concurrent-turns-per-user", Integer.class,
                        d.maxConcurrentTurnsPerUser()),
                env.getProperty("agentic.execution.max-concurrent-summaries", Integer.class,
                        d.maxConcurrentSummaries()));
    }

    /**
     * The host's {@link TaskDecorator} for the framework's threads: the bean named {@value #TASK_DECORATOR}, if any.
     * Looked up by name so a host's other decorators (e.g. for {@code @Async}) are never picked up by accident.
     */
    static TaskDecorator taskDecorator(ListableBeanFactory beanFactory) {
        if (!beanFactory.containsBean(TASK_DECORATOR)) {
            return null;
        }
        LOG.info("Framework tasks run through the host's TaskDecorator '{}'", TASK_DECORATOR);
        return beanFactory.getBean(TASK_DECORATOR, TaskDecorator.class);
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
