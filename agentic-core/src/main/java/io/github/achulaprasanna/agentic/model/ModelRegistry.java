package io.github.achulaprasanna.agentic.model;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves a profile name to a {@link ChatModel}. One model instance per profile, created lazily and shared by
 * every agent that references the profile; different agents can therefore use different models.
 */
public class ModelRegistry {

    private final Map<String, ModelProfile> profiles;
    private final List<ModelProvider> providers;
    private final Map<String, ChatModel> models = new ConcurrentHashMap<>();

    private final TokenCountEstimator estimator;

    public ModelRegistry(Map<String, ModelProfile> profiles, List<ModelProvider> providers) {
        this(profiles, providers, new OpenAiTokenCountEstimator("gpt-4o"));
    }

    /** @param estimator used by the usage log when a model reports no token usage */
    public ModelRegistry(Map<String, ModelProfile> profiles, List<ModelProvider> providers,
            TokenCountEstimator estimator) {
        this.profiles = Map.copyOf(profiles);
        this.providers = List.copyOf(providers);
        this.estimator = estimator;
        checkEveryProfileHasAProvider();
    }

    public Set<String> profileNames() {
        return new TreeSet<>(profiles.keySet());
    }

    public ModelProfile profile(String name) {
        ModelProfile p = profiles.get(name);
        if (p == null) {
            throw new DefinitionException("unknown model profile '" + name + "' (known: " + profileNames() + ")");
        }
        return p;
    }

    public ChatModel chatModel(String profileName) {
        ModelProfile profile = profile(profileName);
        // one instance per profile, wrapped so every call is logged with its token usage
        return models.computeIfAbsent(profileName,
                n -> new ObservedChatModel(providerFor(profile).create(profile), n, estimator));
    }

    private ModelProvider providerFor(ModelProfile profile) {
        return providers.stream()
                .filter(p -> p.supports(profile.provider()))
                .findFirst()
                .orElseThrow(() -> new DefinitionException("model profile '" + profile.name()
                        + "': no ModelProvider supports provider '" + profile.provider() + "'"));
    }

    private void checkEveryProfileHasAProvider() {
        List<String> problems = new ArrayList<>();
        for (ModelProfile p : profiles.values()) {
            if (providers.stream().noneMatch(pr -> pr.supports(p.provider()))) {
                problems.add("model profile '" + p.name() + "': no ModelProvider supports provider '"
                        + p.provider() + "' (registered: "
                        + providers.stream().map(x -> x.getClass().getSimpleName()).toList() + ")");
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
    }
}
