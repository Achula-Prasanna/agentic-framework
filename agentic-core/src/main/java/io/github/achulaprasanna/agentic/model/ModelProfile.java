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
 */
public record ModelProfile(
        String name,
        String provider,
        String modelName,
        String baseUrl,
        Double temperature,
        Duration timeout,
        String apiKeyEnv,
        String apiKey) {

    public ModelProfile {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(provider, "provider");
    }

    @Override
    public String toString() {
        return "ModelProfile[name=" + name + ", provider=" + provider + ", modelName=" + modelName + ", baseUrl="
                + baseUrl + ", temperature=" + temperature + ", timeout=" + timeout + ", apiKeyEnv=" + apiKeyEnv
                + ", apiKey=" + (apiKey == null ? "<none>" : "****") + "]";
    }
}
