package io.github.achulaprasanna.agentic.spring;

import dev.langchain4j.model.TokenCountEstimator;
import java.time.Clock;
import java.util.Objects;

/**
 * Infrastructure the framework needs but does not own the type of: its time source and its token counter. They are
 * published as this one framework-typed bean, never as {@code Clock} or {@code TokenCountEstimator} beans, so adding
 * the framework cannot create a second bean of a type the host already injects by type. Replace the
 * {@code agenticRuntime} bean to use another clock (e.g. in tests) or a model-specific token counter.
 *
 * @param clock               "today" in contexts, turn timestamps, idle-conversation eviction
 * @param tokenCountEstimator tool-result caps, envelope cap, context budget, fit check, usage log
 */
public record AgenticRuntime(Clock clock, TokenCountEstimator tokenCountEstimator) {

    public AgenticRuntime {
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(tokenCountEstimator, "tokenCountEstimator");
    }
}
