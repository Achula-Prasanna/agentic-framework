package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.system.CustomAgent;
import dev.langchain4j.agentic.scope.AgenticScope;
import org.springframework.stereotype.Component;

/**
 * Trivial Java agent proving the custom-agent path. Bean name {@code echoCustomAgent} is referenced by
 * {@code agents/echo-custom.md} ({@code handler: echoCustomAgent}), which also holds its routing description.
 */
@Component("echoCustomAgent")
public class EchoCustomAgent implements CustomAgent {

    @Override
    public Object handle(String task, AgenticScope scope) {
        return "ECHO: " + task;
    }
}
