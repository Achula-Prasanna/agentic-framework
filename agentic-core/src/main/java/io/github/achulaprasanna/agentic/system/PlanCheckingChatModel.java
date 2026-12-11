package io.github.achulaprasanna.agentic.system;

import dev.langchain4j.agentic.supervisor.AgentInvocation;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.internal.JsonParsingUtils;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.model.ModelProvider;
import io.github.achulaprasanna.agentic.execution.TurnFailedException.InvalidModelOutputException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The supervisor's model, with its plans checked. LangChain4j 1.24.1-beta34's {@code SupervisorPlanner} fails the
 * whole turn when a planning reply can't be parsed, names an unknown agent or has no agent name, and returns an empty
 * answer when {@code done} has no response; it has no repair or guardrail hook for its own planner. Here every
 * planning reply is parsed exactly as LangChain4j parses it ({@link JsonParsingUtils#extractAndParseJson}) and checked;
 * a bad one is sent back to the model once with what was wrong ({@code plan-repair} prompt).
 * If it stays bad, {@link InvalidModelOutputException} ends the turn. The model decides the plan; this only checks
 * its shape.
 */
final class PlanCheckingChatModel implements ChatModel {

    private static final Logger LOG = LoggerFactory.getLogger(PlanCheckingChatModel.class);

    private final ChatModel delegate;
    private final Set<String> agents;
    private final String repairTemplate;
    /** One repair: a model that can't fix its plan when told exactly what is wrong rarely does on a second try. */
    static final int REPAIRS = 1;

    PlanCheckingChatModel(ChatModel delegate, Set<String> agents, String repairTemplate) {
        this.delegate = delegate;
        this.agents = Set.copyOf(agents);
        this.repairTemplate = repairTemplate;
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        ChatResponse response = delegate.chat(request);
        List<ChatMessage> messages = new ArrayList<>(request.messages());
        for (int attempt = 0; ; attempt++) {
            Optional<String> problem = problem(response.aiMessage().text());
            if (problem.isEmpty()) {
                return response;
            }
            if (attempt >= REPAIRS) {
                throw new InvalidModelOutputException("the supervisor's plan stayed invalid after " + REPAIRS
                        + " repair(s): " + problem.get());
            }
            LOG.warn("Supervisor plan rejected ({}); asking the model again", problem.get());
            messages.add(response.aiMessage().hasToolExecutionRequests()
                    ? AiMessage.from(String.valueOf(response.aiMessage().text()))
                    : response.aiMessage());
            messages.add(UserMessage.from(PromptTemplate.from(repairTemplate).apply(Map.of(
                            "problem", problem.get(),
                            "agents", String.join(", ", new TreeSet<>(agents))))
                    .text()));
            response = delegate.chat(request.toBuilder().messages(List.copyOf(messages)).build());
        }
    }

    /** What is wrong with a planning reply, if anything (only its shape: the choice is the model's). */
    Optional<String> problem(String text) {
        if (text == null || text.isBlank()) {
            return Optional.of("the reply was empty");
        }
        AgentInvocation plan;
        try {
            plan = JsonParsingUtils.extractAndParseJson(text, AgentInvocation.class).value();
        } catch (Exception e) {
            return Optional.of("it is not the JSON object asked for");
        }
        if (plan == null || plan.getAgentName() == null || plan.getAgentName().isBlank()) {
            return Optional.of("it has no \"agentName\"");
        }
        String name = plan.getAgentName();
        if (name.equalsIgnoreCase("done")) {
            Object response = plan.getArguments() == null ? null : plan.getArguments().get("response");
            return response == null || response.toString().isBlank()
                    ? Optional.of("\"done\" needs a non-empty \"response\" with the answer for the user")
                    : Optional.empty();
        }
        return agents.contains(name)
                ? Optional.empty()
                : Optional.of("there is no agent named \"" + name + "\"");
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return List.of(); // the delegate notifies its own listeners
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }
}
