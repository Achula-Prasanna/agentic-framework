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
 * agentic.memory.max-messages   = 20
 * </pre>
 *
 * A host can replace a bean (e.g. {@code agentDefinitionSource}) by defining one with the same name; plain Spring
 * contexts allow bean-definition overriding by default.
 */
@Configuration(proxyBeanMethods = false)
@PropertySource(value = "classpath:agentic.properties", ignoreResourceNotFound = true)
public class AgenticFrameworkConfiguration {

    @Bean
    public AgenticLimits agenticLimits(Environment env) {
        AgenticLimits d = AgenticLimits.DEFAULTS;
        return new AgenticLimits(
                env.getProperty("agentic.limits.max-iterations", Integer.class, d.maxIterations()),
                parseDuration(env.getProperty("agentic.limits.timeout"), d.timeout()),
                env.getProperty("agentic.memory.max-messages", Integer.class, d.memoryMaxMessages()));
    }

    @Bean
    public DefinitionSource agentDefinitionSource(Environment env) {
        return new ClasspathDefinitionSource(
                env.getProperty("agentic.definitions.location", "classpath:/agents/"),
                env.getProperty("agentic.prompts.location", "classpath:/prompts/"));
    }

    @Bean
    public ModelRegistry agenticModelRegistry(
            Environment env, ResourceLoader resourceLoader, ListableBeanFactory beanFactory) {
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
        return new ModelRegistry(profiles, modelProviders(beanFactory, resourceLoader.getClassLoader()));
    }

    @Bean
    public AgenticSystem agenticSystem(
            DefinitionSource agentDefinitionSource,
            ModelRegistry agenticModelRegistry,
            ListableBeanFactory beanFactory,
            AgenticLimits agenticLimits) {
        Map<String, CustomAgent> customAgents = beanFactory.getBeansOfType(CustomAgent.class);
        var definitions = agentDefinitionSource.load();
        DefinitionValidator.validate(definitions, agenticModelRegistry.profileNames(), customAgents.keySet());
        return new AgenticSystemBuilder(agenticModelRegistry, customAgents, agenticLimits).build(definitions);
    }

    @Bean(destroyMethod = "close")
    public AgenticAssistant agenticAssistant(AgenticSystem agenticSystem, AgenticLimits agenticLimits) {
        return new AgenticAssistant(agenticSystem, agenticLimits);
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
