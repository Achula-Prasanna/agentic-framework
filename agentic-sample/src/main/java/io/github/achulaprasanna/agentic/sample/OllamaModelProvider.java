package io.github.achulaprasanna.agentic.sample;

import io.github.achulaprasanna.agentic.model.ModelProfile;
import io.github.achulaprasanna.agentic.model.ModelProvider;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;

/**
 * Second {@link ModelProvider}, living outside the framework module and registered only through
 * {@code META-INF/services}, to prove the extension point. Use {@code provider: ollama} in {@code models.yaml}.
 */
public class OllamaModelProvider implements ModelProvider {

    @Override
    public boolean supports(String providerName) {
        return "ollama".equals(providerName);
    }

    @Override
    public ChatModel create(ModelProfile p) {
        var builder = OllamaChatModel.builder()
                .httpClientBuilder(new JdkHttpClientBuilder())
                .baseUrl(p.baseUrl() != null ? p.baseUrl() : "http://localhost:11434")
                .modelName(p.modelName());
        if (p.structuredOutput()) {
            builder.supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }
        if (p.maxOutputTokens() != null) {
            builder.numPredict(p.maxOutputTokens());
        }
        if (p.temperature() != null) {
            builder.temperature(p.temperature());
        }
        if (p.timeout() != null) {
            builder.timeout(p.timeout());
        }
        return builder.build();
    }
}
