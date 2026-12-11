package io.github.achulaprasanna.agentic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.system.AgenticSystem;
import io.github.achulaprasanna.agentic.system.AgenticSystemHolder;
import io.github.achulaprasanna.agentic.model.ModelRegistry;
import io.github.achulaprasanna.agentic.model.ObservedChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Starts the real sample context (no LLM call is made: building models does not contact the server). */
class SampleWiringTest {

    @Test
    void sampleAgentsAndModelsWireUp() {
        try (var ctx = new AnnotationConfigApplicationContext(SampleConfiguration.class)) {
            AgenticSystem system = ctx.getBean(AgenticSystemHolder.class).current();

            assertThat(system.definition().id()).isEqualTo("abc-supervisor");
            assertThat(system.registeredSubAgentNames())
                    .containsExactlyInAnyOrder("project-specialist", "time-specialist", "resource-specialist",
                            "conversation-history", "echo");
            assertThat(system.definition().systemPrompt())
                    .contains("shown to the user VERBATIM")
                    .contains("plain business English"); // include resolved
            assertThat(system.subAgents())
                    .filteredOn(d -> d.id().endsWith("-specialist"))
                    .allSatisfy(d -> assertThat(d.systemPrompt()).contains("NEVER make up data"));
            // every specialist gets the abc_ tools of its domain, and every tool has an agent
            var binding = system.toolBinding();
            assertThat(binding.toolsByAgent().get("project-specialist")).hasSize(6); // incl. resource allocation, task progress
            assertThat(binding.toolsByAgent().get("time-specialist")).hasSize(5); // 3 reads, 2 writes
            assertThat(binding.toolsByAgent().get("resource-specialist")).hasSize(3);
            assertThat(binding.toolsByAgent().get("conversation-history"))
                    .containsExactly("conversation_get_turns", "conversation_search");
            assertThat(binding.unselectedTools()).isEmpty();
            assertThat(binding.emptySelections()).isEmpty();
            // skills: loaded with their descriptions, listed per specialist, preamble appended
            var skills = system.skills();
            assertThat(skills.names())
                    .containsExactlyInAnyOrder("abc-response-style", "project-health-rules", "timesheet-policies",
                            "write-actions");
            assertThat(skills.forAgent(List.copyOf(skills.names())).formatAvailableSkills())
                    .contains("lists and tables, dates and periods")
                    .contains("whether a time sheet was submitted or approved");
            assertThat(system.subAgents()).filteredOn(d -> d.id().equals("project-specialist")).singleElement()
                    .satisfies(d -> {
                        assertThat(d.skills()).containsExactly("abc-response-style", "project-health-rules",
                                "write-actions");
                        assertThat(d.systemPrompt()).contains("activate_skill");
                    });

            ModelRegistry models = ctx.getBean(ModelRegistry.class);
            // every registry model is wrapped for the usage log; the provider's model is inside
            assertThat(((ObservedChatModel) models.chatModel("default")).delegate()).isInstanceOf(OpenAiChatModel.class);
            // second provider, discovered through META-INF/services of this module
            assertThat(((ObservedChatModel) models.chatModel("local-ollama")).delegate())
                    .isInstanceOf(OllamaChatModel.class);
            assertThat(ctx.getBean("echoCustomAgent")).isInstanceOf(EchoCustomAgent.class);
        }
    }
}
