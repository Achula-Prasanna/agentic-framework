package io.github.achulaprasanna.agentic.support;

import io.github.achulaprasanna.agentic.model.ModelProfile;
import io.github.achulaprasanna.agentic.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** {@code provider: scripted} -> one {@link ScriptedChatModel} per profile. */
public class ScriptedModelProvider implements ModelProvider {

    private final Map<String, ScriptedChatModel> models = new ConcurrentHashMap<>();

    @Override
    public boolean supports(String providerName) {
        return "scripted".equals(providerName);
    }

    @Override
    public ChatModel create(ModelProfile profile) {
        return models.computeIfAbsent(profile.name(), n -> new ScriptedChatModel(n, profile.structuredOutput()));
    }

    public ScriptedChatModel model(String profileName) {
        return models.computeIfAbsent(profileName, ScriptedChatModel::new);
    }
}
