package io.github.achulaprasanna.agentic.support;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test double. Calls made by LangChain4j's supervisor planner (recognised by its built-in system prompt) are answered
 * from a script of JSON agent invocations. Any other call (a specialist) is answered from the specialist script if
 * one is set ({@link #specialist}: text answers and {@link #toolCall tool calls}); otherwise it echoes its system
 * prompt's first line and the task, so tests can assert which specialist ran with which input.
 */
public class ScriptedChatModel implements ChatModel {

    /** Marker from LangChain4j's PlannerAgent system prompt (1.24.1-beta34). */
    static final String PLANNER_MARKER = "You are a planner expert";

    private final String name;
    private final Deque<String> plannerScript = new ArrayDeque<>();
    private final Deque<AiMessage> specialistScript = new ArrayDeque<>();
    private static final AtomicInteger TOOL_CALL_IDS = new AtomicInteger();
    private final List<ChatRequest> requests = new ArrayList<>();

    public ScriptedChatModel(String name) {
        this.name = name;
    }

    public synchronized ScriptedChatModel plan(String... jsonInvocations) {
        plannerScript.clear();
        plannerScript.addAll(List.of(jsonInvocations));
        return this;
    }

    /** Answers for specialist calls, in order: {@link #toolCall} messages and/or {@link AiMessage#from(String)}. */
    public synchronized ScriptedChatModel specialist(AiMessage... replies) {
        specialistScript.clear();
        specialistScript.addAll(List.of(replies));
        return this;
    }

    /** An assistant message asking LangChain4j to run one tool with the given JSON arguments. */
    public static AiMessage toolCall(String toolName, String argumentsJson) {
        return AiMessage.from(ToolExecutionRequest.builder()
                .id("call-" + TOOL_CALL_IDS.incrementAndGet())
                .name(toolName)
                .arguments(argumentsJson)
                .build());
    }

    public synchronized List<ChatRequest> requests() {
        return List.copyOf(requests);
    }

    public String name() {
        return name;
    }

    @Override
    public synchronized ChatResponse doChat(ChatRequest request) {
        requests.add(request);
        String system = systemText(request.messages());
        String reply;
        if (system.contains(PLANNER_MARKER)) {
            if (plannerScript.isEmpty()) {
                throw new AssertionError("planner called more often than scripted");
            }
            reply = plannerScript.poll();
        } else if (!specialistScript.isEmpty()) {
            return ChatResponse.builder().aiMessage(specialistScript.poll()).build();
        } else {
            String firstLine = system.lines().findFirst().orElse("");
            reply = "[" + firstLine + "] handled: " + lastUserText(request.messages());
        }
        return ChatResponse.builder().aiMessage(AiMessage.from(reply)).build();
    }

    static String systemText(List<ChatMessage> messages) {
        return messages.stream()
                .filter(SystemMessage.class::isInstance)
                .map(m -> ((SystemMessage) m).text())
                .findFirst()
                .orElse("");
    }

    static String lastUserText(List<ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage u) {
                return u.singleText();
            }
        }
        return "";
    }
}
