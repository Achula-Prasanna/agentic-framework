package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.abc.AbcToolsConfiguration;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * What a host application does: enable the framework and contribute its tools (here the {@code abc_} tools on the
 * mock gateway). Agents, prompts, skills and models come from the files under {@code src/main/resources}.
 */
@Configuration
@EnableAgenticFramework
@Import(AbcToolsConfiguration.class)
public class SampleConfiguration {}
