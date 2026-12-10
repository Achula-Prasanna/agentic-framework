package io.github.achulaprasanna.agentic.model;

import java.time.Duration;
import java.util.Objects;

/**
 * A named model configuration from {@code models.yaml}.
 *
 * @param name        profile name referenced by {@code model:} in agent definitions
 * @param provider    provider name, matched by {@link ModelProvider#supports(String)}
 * @param modelName   provider-specific model name
 * @param baseUrl     endpoint base URL (may be {@code null} to use the provider default)
 * @param temperature sampling temperature (may be {@code null})
 * @param timeout     per-request timeout of the model client (may be {@code null})
 * @param apiKeyEnv   name of the environment variable holding the API key (may be {@code null})
 * @param apiKey      the API key value read from {@code apiKeyEnv} at load time; never read from a file
 * @param structuredOutput the model honours a JSON-schema response format ({@code structuredOutput: true}); providers
 *                    then declare LangChain4j's {@code RESPONSE_FORMAT_JSON_SCHEMA} capability, otherwise structured
 *                    replies are requested through prompt instructions
 * @param contextWindow the model's context window in tokens ({@code contextWindow}), or {@code null} if not declared;
 *                    when declared, startup checks that every agent using the profile fits
 * @param maxOutputTokens cap on one reply ({@code maxOutputTokens}), passed to the provider, or {@code null}
 */
public record ModelProfile(
        String name,
        String provider,
        String modelName,
        String baseUrl,
        Double temperature,
        Duration timeout,
        String apiKeyEnv,
        String apiKey,
        boolean structuredOutput,
        Integer contextWindow,
        Integer maxOutputTokens) {

    public ModelProfile {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(provider, "provider");
    }

    /** A profile without structured output. */
    public ModelProfile(
            String name,
            String provider,
            String modelName,
            String baseUrl,
            Double temperature,
            Duration timeout,
            String apiKeyEnv,
            String apiKey) {
        this(name, provider, modelName, baseUrl, temperature, timeout, apiKeyEnv, apiKey, false, null, null);
    }

    @Override
    public String toString() {
        return "ModelProfile[name=" + name + ", provider=" + provider + ", modelName=" + modelName + ", baseUrl="
                + baseUrl + ", temperature=" + temperature + ", timeout=" + timeout + ", apiKeyEnv=" + apiKeyEnv
                + ", apiKey=" + (apiKey == null ? "<none>" : "****") + ", structuredOutput=" + structuredOutput + ", contextWindow=" + contextWindow + ", maxOutputTokens="
                + maxOutputTokens + "]";
    }
}
