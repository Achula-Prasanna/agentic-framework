package io.github.achulaprasanna.agentic.spring;

import io.github.achulaprasanna.agentic.action.ActionSettings;
import io.github.achulaprasanna.agentic.execution.ExecutionSettings;
import io.github.achulaprasanna.agentic.memory.MemorySettings;
import io.github.achulaprasanna.agentic.model.ModelProfiles;
import io.github.achulaprasanna.agentic.response.EnvelopeSettings;
import io.github.achulaprasanna.agentic.system.AgenticLimits;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The framework's settings, one bean per group, each read from {@code agentic.*} properties with the record's
 * defaults (the property list is in {@link AgenticFrameworkConfiguration}). Imported by it.
 */
@Configuration(proxyBeanMethods = false)
public class AgenticSettingsConfiguration {

    @Bean
    public AgenticLimits agenticLimits(Environment env) {
        AgenticLimits d = AgenticLimits.DEFAULTS;
        return new AgenticLimits(
                env.getProperty("agentic.limits.max-iterations", Integer.class, d.maxIterations()),
                duration(env, "agentic.limits.timeout", d.timeout()));
    }

    @Bean
    public MemorySettings agenticMemorySettings(Environment env) {
        MemorySettings d = MemorySettings.DEFAULTS;
        return new MemorySettings(
                env.getProperty("agentic.memory.recent-turns", Integer.class, d.recentTurns()),
                env.getProperty("agentic.memory.summary-max-tokens", Integer.class, d.summaryMaxTokens()),
                env.getProperty("agentic.memory.planner-max-tokens", Integer.class, d.plannerMaxTokens()),
                duration(env, "agentic.memory.idle-timeout", d.idleTimeout()));
    }

    @Bean
    public ToolSettings agenticToolSettings(Environment env) {
        ToolSettings d = ToolSettings.DEFAULTS;
        return new ToolSettings(
                env.getProperty("agentic.tools.max-result-tokens", Integer.class, d.maxResultTokens()),
                env.getProperty("agentic.tools.max-calls", Integer.class, d.maxToolCalls()));
    }

    @Bean
    public EnvelopeSettings agenticEnvelopeSettings(Environment env) {
        EnvelopeSettings d = EnvelopeSettings.DEFAULTS;
        return new EnvelopeSettings(
                env.getProperty("agentic.envelope.max-tokens", Integer.class, d.maxTokens()),
                env.getProperty("agentic.envelope.repair-retries", Integer.class, d.repairRetries()));
    }

    @Bean
    public ActionSettings agenticActionSettings(Environment env) {
        ActionSettings d = ActionSettings.DEFAULTS;
        return new ActionSettings(
                duration(env, "agentic.actions.ttl", d.ttl()),
                env.getProperty("agentic.actions.context-actions", Integer.class, d.contextActions()),
                env.getProperty("agentic.actions.max-changes", Integer.class, d.maxChanges()));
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

    /** A duration property ({@code 30s}, {@code 5m}, {@code 2h}, ISO-8601 too), or the default if unset. */
    static Duration duration(Environment env, String key, Duration fallback) {
        String value = env.getProperty(key);
        return value == null ? fallback : ModelProfiles.duration(value, key);
    }
}
