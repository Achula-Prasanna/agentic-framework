package io.github.achulaprasanna.agentic.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import dev.langchain4j.model.openai.OpenAiChatModel;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class ModelRegistryTest {

    private static final UnaryOperator<String> NO_PLACEHOLDERS = s -> s;

    @Test
    void parsesProfilesWithPlaceholdersAndEnvApiKey() {
        String yaml = """
                profiles:
                  default:
                    provider: openai-compatible
                    modelName: "${MODEL}"
                    baseUrl: http://localhost:1234/v1
                    temperature: 0.2
                    timeout: 90s
                    apiKeyEnv: MY_KEY
                  fast:
                    provider: openai
                    modelName: gpt-4o-mini
                    timeout: PT30S
                """;
        Map<String, ModelProfile> profiles = ModelProfiles.parse(
                yaml,
                "models.yaml",
                s -> s.replace("${MODEL}", "qwen2.5"),
                env -> env.equals("MY_KEY") ? "secret" : null);

        ModelProfile d = profiles.get("default");
        assertThat(d.provider()).isEqualTo("openai-compatible");
        assertThat(d.modelName()).isEqualTo("qwen2.5");
        assertThat(d.baseUrl()).isEqualTo("http://localhost:1234/v1");
        assertThat(d.temperature()).isEqualTo(0.2);
        assertThat(d.timeout()).isEqualTo(Duration.ofSeconds(90));
        assertThat(d.apiKey()).isEqualTo("secret");
        assertThat(d.toString()).doesNotContain("secret");
        assertThat(profiles.get("fast").timeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(profiles.get("fast").apiKey()).isNull();
    }

    @Test
    void apiKeyValuesInTheFileAreRejected() {
        String yaml = """
                profiles:
                  default:
                    provider: openai
                    apiKey: sk-123
                """;
        assertThatThrownBy(() -> ModelProfiles.parse(yaml, "models.yaml", NO_PLACEHOLDERS, e -> null))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("models.yaml profile 'default': unknown field(s) [apiKey]")
                .hasMessageContaining("apiKeyEnv");
    }

    @Test
    void missingProviderAndBadDurationFail() {
        assertThatThrownBy(() -> ModelProfiles.parse(
                        "profiles:\n  a:\n    modelName: x\n", "models.yaml", NO_PLACEHOLDERS, e -> null))
                .hasMessageContaining("profile 'a': missing 'provider'");
        assertThatThrownBy(() -> ModelProfiles.parse(
                        "profiles:\n  a:\n    provider: openai\n    timeout: soon\n",
                        "models.yaml",
                        NO_PLACEHOLDERS,
                        e -> null))
                .hasMessageContaining("invalid duration 'soon'");
    }

    @Test
    void resolvesOneSharedModelPerProfileSoAgentsCanUseDifferentModels() {
        var scripted = new ScriptedModelProvider();
        var registry = new ModelRegistry(
                Map.of(
                        "default", new ModelProfile("default", "scripted", "m1", null, null, null, null, null, false, null, null),
                        "fast", new ModelProfile("fast", "scripted", "m2", null, null, null, null, null, false, null, null)),
                List.of(scripted));

        assertThat(registry.chatModel("default")).isSameAs(registry.chatModel("default"));
        assertThat(registry.chatModel("default")).isNotSameAs(registry.chatModel("fast"));
        assertThat(((ScriptedChatModel) ((ObservedChatModel) registry.chatModel("fast")).delegate()).name())
                .isEqualTo("fast");
        assertThat(registry.profileNames()).containsExactly("default", "fast");
    }

    @Test
    void unknownProviderFailsAtStartup() {
        assertThatThrownBy(() -> new ModelRegistry(
                        Map.of("x", new ModelProfile("x", "watson", "m", null, null, null, null, null, false, null, null)),
                        List.of(new OpenAiCompatibleModelProvider())))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("model profile 'x': no ModelProvider supports provider 'watson'");
    }

    @Test
    void unknownProfileFails() {
        var registry = new ModelRegistry(
                Map.of("default", new ModelProfile("default", "openai", "m", null, null, null, null, null, false, null, null)),
                List.of(new OpenAiCompatibleModelProvider()));
        assertThatThrownBy(() -> registry.chatModel("nope")).hasMessageContaining("unknown model profile 'nope'");
    }

    @Test
    void openAiCompatibleProviderBuildsAnOpenAiChatModelWithoutContactingTheServer() {
        var provider = new OpenAiCompatibleModelProvider();
        assertThat(provider.supports("lmstudio")).isTrue();
        assertThat(provider.supports("ollama")).isFalse();
        var model = provider.create(new ModelProfile(
                "local", "lmstudio", "qwen2.5", "http://localhost:1234/v1", 0.0, Duration.ofSeconds(5), null, null, false, null, null));
        assertThat(model).isInstanceOf(OpenAiChatModel.class);
    }

    @Test
    void parsesContextWindowAndMaxOutputTokens() {
        var profiles = ModelProfiles.parse("""
                profiles:
                  default:
                    provider: scripted
                    contextWindow: 32768
                    maxOutputTokens: "${OUT:1500}"
                """, "models.yaml", v -> v.replace("${OUT:1500}", "1500"), name -> null);
        assertThat(profiles.get("default").contextWindow()).isEqualTo(32768);
        assertThat(profiles.get("default").maxOutputTokens()).isEqualTo(1500);

        assertThatThrownBy(() -> ModelProfiles.parse("""
                profiles:
                  default:
                    provider: scripted
                    contextWindow: big
                """, "models.yaml", v -> v, name -> null))
                .hasMessageContaining("'contextWindow' must be a whole number > 0, was 'big'");
    }

    @Test
    void everyModelIsWrappedForTheUsageLogWithoutChangingItsBehaviour() {
        var registry = new ModelRegistry(Map.of("fast", new ModelProfile("fast", "scripted", "m", null, null, null,
                        null, null, true, null, null)),
                List.of(new ScriptedModelProvider()));
        var model = (ObservedChatModel) registry.chatModel("fast");

        assertThat(model.listeners()).hasSize(1);
        assertThat(model.supportedCapabilities())
                .containsExactly(dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        CurrentAgent.enter("alpha");
        try {
            assertThat(CurrentAgent.name()).isEqualTo("alpha");
            assertThat(model.chat("hello")).contains("handled: hello");
        } finally {
            CurrentAgent.exit();
        }
        assertThat(CurrentAgent.name()).isEqualTo("-");
    }
}
