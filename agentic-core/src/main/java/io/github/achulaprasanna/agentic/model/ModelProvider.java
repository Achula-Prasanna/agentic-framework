package io.github.achulaprasanna.agentic.model;

import dev.langchain4j.model.chat.ChatModel;

/**
 * Creates LangChain4j {@link ChatModel}s for one family of providers. Implementations are discovered from Spring
 * beans and from {@code META-INF/services/io.github.achulaprasanna.agentic.model.ModelProvider} (ServiceLoader).
 */
public interface ModelProvider {

    /** @return whether this provider handles profiles with {@code provider: <providerName>} */
    boolean supports(String providerName);

    /** Builds a model for the profile. Called once per profile; the result is shared by all agents using it. */
    ChatModel create(ModelProfile profile);
}
