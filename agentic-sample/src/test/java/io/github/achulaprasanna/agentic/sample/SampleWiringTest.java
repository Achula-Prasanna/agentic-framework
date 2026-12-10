package io.github.achulaprasanna.agentic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Starts the real sample context (no LLM call is made: building models does not contact the server). */
class SampleWiringTest {

    @Test
    void sampleAgentsAndModelsWireUp() {
        try (var ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class)) {
            AgenticSystem system = ctx.getBean(AgenticSystem.class);

            assertThat(system.definition().id()).isEqualTo("abc-supervisor");
            assertThat(system.registeredSubAgentNames())
                    .containsExactlyInAnyOrder("project-specialist", "time-specialist", "resource-specialist", "echo");
            assertThat(system.definition().systemPrompt())
                    .contains("shown to the user VERBATIM")
                    .contains("plain business English"); // include resolved
            assertThat(system.subAgents())
                    .filteredOn(d -> d.id().endsWith("-specialist"))
                    .allSatisfy(d -> assertThat(d.systemPrompt()).contains("NEVER make up data"));

            ModelRegistry models = ctx.getBean(ModelRegistry.class);
            assertThat(models.chatModel("default")).isInstanceOf(OpenAiChatModel.class);
            // second provider, discovered through META-INF/services of this module
            assertThat(models.chatModel("local-ollama")).isInstanceOf(OllamaChatModel.class);
            assertThat(ctx.getBean("echoCustomAgent")).isInstanceOf(EchoCustomAgent.class);
        }
    }
}
