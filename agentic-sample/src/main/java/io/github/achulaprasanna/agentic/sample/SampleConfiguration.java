package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/** What a host application does: enable the framework and contribute its own beans (here: the echo agent). */
@Configuration
@EnableAgenticFramework
@ComponentScan(basePackageClasses = EchoCustomAgent.class)
public class SampleConfiguration {}
