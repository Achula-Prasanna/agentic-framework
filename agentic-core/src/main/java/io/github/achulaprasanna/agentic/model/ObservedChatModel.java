package io.github.achulaprasanna.agentic.model;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Every model the {@link ModelRegistry} hands out, whatever its provider: delegates to the provider's model and adds a
 * LangChain4j {@link ChatModelListener} that logs token usage per call (logger
 * {@code io.github.achulaprasanna.agentic.usage}), so budgets can be tuned with data. Capabilities and default parameters
 * are the delegate's, so structured output and the like behave exactly as without the wrapper.
 */
public final class ObservedChatModel implements ChatModel {

    static final Logger USAGE = LoggerFactory.getLogger("io.github.achulaprasanna.agentic.usage");
    /** At DEBUG: every model call in full (messages, offered tools, response format, reply). For diagnosis only. */
    static final Logger TRACE = LoggerFactory.getLogger("io.github.achulaprasanna.agentic.trace");

    private final ChatModel delegate;
    private final List<ChatModelListener> listeners;

    public ObservedChatModel(ChatModel delegate, String profileName, TokenCountEstimator estimator) {
        this.delegate = delegate;
        this.listeners = List.of(new UsageListener(profileName, estimator));
    }

    public ChatModel delegate() {
        return delegate;
    }

    @Override
    public ChatResponse doChat(ChatRequest chatRequest) {
        return delegate.chat(chatRequest);
    }

    @Override
    public CompletableFuture<ChatResponse> doChatAsync(ChatRequest chatRequest) {
        return delegate.chatAsync(chatRequest);
    }

    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    /** Logs one line per call: profile, agent, input/output tokens (reported, or estimated if the model reports none). */
    static final class UsageListener implements ChatModelListener {

        private final String profile;
        private final TokenCountEstimator estimator;

        UsageListener(String profile, TokenCountEstimator estimator) {
            this.profile = profile;
            this.estimator = estimator;
        }

        @Override
        public void onResponse(ChatModelResponseContext context) {
            if (TRACE.isDebugEnabled()) {
                var request = context.chatRequest();
                StringBuilder sb = new StringBuilder();
                sb.append("profile=").append(profile).append(" agent=").append(CurrentAgent.name())
                        .append("\n  tools=").append(request.toolSpecifications() == null ? "[]"
                                : request.toolSpecifications().stream().map(t -> t.name()).toList())
                        .append(" responseFormat=").append(request.responseFormat() == null ? "none"
                                : request.responseFormat().type());
                request.messages().forEach(m -> sb.append("\n  > ").append(m));
                sb.append("\n  < ").append(context.chatResponse().aiMessage());
                TRACE.debug(sb.toString());
            }
            if (!USAGE.isInfoEnabled()) {
                return;
            }
            TokenUsage usage = context.chatResponse().metadata() == null
                    ? null
                    : context.chatResponse().metadata().tokenUsage();
            if (usage != null && usage.inputTokenCount() != null) {
                USAGE.info("profile={} agent={} inputTokens={} outputTokens={} messages={}", profile,
                        CurrentAgent.name(), usage.inputTokenCount(), usage.outputTokenCount(),
                        context.chatRequest().messages().size());
            } else {
                USAGE.info("profile={} agent={} inputTokens~{} (estimated) messages={}", profile,
                        CurrentAgent.name(), estimate(context.chatRequest().messages()),
                        context.chatRequest().messages().size());
            }
        }

        private int estimate(List<ChatMessage> messages) {
            return messages.stream().mapToInt(m -> estimator.estimateTokenCountInText(m.toString())).sum();
        }
    }
}
