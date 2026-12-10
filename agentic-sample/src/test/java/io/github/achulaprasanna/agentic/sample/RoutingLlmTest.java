package io.github.achulaprasanna.agentic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.context.RequestContext;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Routing against a real model (LM Studio by default, see models.yaml). Skipped in a normal build; run with
 * {@code mvn verify -Pllm}. Results depend on the model: small local models may route less reliably.
 */
@Tag("llm")
class RoutingLlmTest {

    private static AnnotationConfigApplicationContext ctx;
    private static AgenticAssistant assistant;

    @BeforeAll
    static void start() {
        ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class);
        assistant = ctx.getBean(AgenticAssistant.class);
    }

    @AfterAll
    static void stop() {
        if (ctx != null) {
            ctx.close();
        }
    }

    static Stream<Arguments> cases() {
        return Stream.of(
                Arguments.of("What's the status of project Apollo?", Set.of("project-specialist")),
                Arguments.of("Did I submit last week's timesheet?", Set.of("time-specialist")),
                Arguments.of("Who is overallocated next month?", Set.of("resource-specialist")),
                Arguments.of("Hi!", Set.of()),
                Arguments.of("Apollo status and my missing timesheets", Set.of("project-specialist", "time-specialist")),
                Arguments.of("Which tasks of project 30123 are not started yet?", Set.of("project-specialist")),
                Arguments.of("Who has Java skills?", Set.of("resource-specialist")),
                Arguments.of("Why was Lena's timesheet rejected?", Set.of("time-specialist")));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("cases")
    void routes(String message, Set<String> expectedAgents) {
        AssistantReply reply = assistant.chat(
                RequestContext.of(UUID.randomUUID().toString(), ConsoleChatDemo.DEMO_USER), message);
        System.out.println(message + "\n  -> " + reply.invokedAgents() + "\n  " + reply.answer());

        assertThat(Set.copyOf(reply.invokedAgents())).isEqualTo(expectedAgents);
        assertThat(reply.answer()).isNotBlank();
    }
}
