package io.github.achulaprasanna.agentic.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;

/** Put on a host {@code @Configuration} class to import {@link AgenticFrameworkConfiguration}. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Import(AgenticFrameworkConfiguration.class)
public @interface EnableAgenticFramework {}
