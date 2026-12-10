package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.abc.AbcToolsConfiguration;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * What a host application does: enable the framework and contribute its own beans (here: the echo agent and the
 * abc_ read tools on the mock gateway).
 */
@Configuration
@EnableAgenticFramework
@Import(AbcToolsConfiguration.class)
@ComponentScan(basePackageClasses = EchoCustomAgent.class)
public class SampleConfiguration {}
