package io.github.achulaprasanna.agentic.model;

import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.openai.OpenAiChatModel;
import java.util.Set;

/**
 * OpenAI and any OpenAI-compatible endpoint (LM Studio, vLLM, LiteLLM...), via LangChain4j's {@link OpenAiChatModel}
 * on the JDK HTTP client. Provider names: {@code openai}, {@code openai-compatible}, {@code lmstudio}.
 */
public class OpenAiCompatibleModelProvider implements ModelProvider {

    private static final Set<String> NAMES = Set.of("openai", "openai-compatible", "lmstudio");

    @Override
    public boolean supports(String providerName) {
        return NAMES.contains(providerName);
    }

    @Override
    public ChatModel create(ModelProfile p) {
        var builder = OpenAiChatModel.builder()
                .httpClientBuilder(new JdkHttpClientBuilder())
                .modelName(p.modelName())
                .apiKey(p.apiKey()); // null is fine for LM Studio: no Authorization header is sent
        if (p.baseUrl() != null) {
            builder.baseUrl(p.baseUrl());
        }
        if (p.structuredOutput()) {
            // LangChain4j then sends a JSON-schema response format for structured return types
            builder.supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }
        if (p.maxOutputTokens() != null) {
            builder.maxTokens(p.maxOutputTokens());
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
