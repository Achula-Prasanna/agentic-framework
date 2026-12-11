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
import dev.langchain4j.model.chat.Capability;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /** First words of the framework's default conversation-summary prompt. */
    static final String SUMMARIZER_MARKER = "You maintain the running summary of a conversation";
    private final Deque<String> summaryScript = new ArrayDeque<>();

    private final String name;
    private final Deque<String> plannerScript = new ArrayDeque<>();
    private final Deque<AiMessage> specialistScript = new ArrayDeque<>();
    private static final AtomicInteger TOOL_CALL_IDS = new AtomicInteger();
    private static final tools.jackson.databind.ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder().build();
    private final List<ChatRequest> requests = new ArrayList<>();

    private final Set<Capability> capabilities;

    public ScriptedChatModel(String name) {
        this(name, false);
    }

    /** @param structuredOutput declare RESPONSE_FORMAT_JSON_SCHEMA, as a model profile with structuredOutput does */
    public ScriptedChatModel(String name, boolean structuredOutput) {
        this.name = name;
        this.capabilities = structuredOutput ? Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA) : Set.of();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return capabilities;
    }

    /** A specialist reply: a {@code specialist-response-v1} envelope with this status and answer. */
    public static AiMessage envelope(String status, String answer) {
        return AiMessage.from(envelopeJson(status, answer));
    }

    static String envelopeJson(String status, String answer) {
        return JSON.writeValueAsString(Map.of("status", status, "findings", answer));
    }

    public synchronized ScriptedChatModel plan(String... jsonInvocations) {
        plannerScript.clear();
        plannerScript.addAll(List.of(jsonInvocations));
        return this;
    }

    /** Answers for summarizer calls, in order (default: "SUMMARY #n"). */
    public synchronized ScriptedChatModel summaries(String... texts) {
        summaryScript.clear();
        summaryScript.addAll(List.of(texts));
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

    /**
     * A scripted reply that makes the model call fail instead, as a provider or proxy would: {@code http} (HTTP 503),
     * {@code timeout}, {@code refused} (content filter), {@code ratelimit}, {@code hang} (blocks until interrupted). Usable in every script.
     */
    public static String failure(String kind) {
        return FAIL + kind;
    }

    /** {@link #failure} as a specialist reply. */
    public static AiMessage failing(String kind) {
        return AiMessage.from(failure(kind));
    }

    static final String FAIL = "!fail:";

    private static RuntimeException failureFor(String reply) {
        String kind = reply.substring(FAIL.length());
        return switch (kind) {
            case "http" -> new dev.langchain4j.exception.HttpException(503, "upstream unavailable");
            case "timeout" -> new dev.langchain4j.exception.TimeoutException("request timed out");
            case "refused" -> new dev.langchain4j.exception.ContentFilteredException("blocked by content filter");
            case "ratelimit" -> new dev.langchain4j.exception.RateLimitException("too many requests");
            case "hang" -> {
                try {
                    Thread.sleep(30_000); // a model that never answers; ends only by interruption
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                yield new dev.langchain4j.exception.TimeoutException("no answer");
            }
            default -> throw new IllegalArgumentException("unknown failure kind " + kind);
        };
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
        if (lastUserText(request.messages()).startsWith(SUMMARIZER_MARKER)) {
            reply = summaryScript.isEmpty() ? "SUMMARY #" + requests.size() : summaryScript.poll();
        } else if (system.contains(PLANNER_MARKER)) {
            if (plannerScript.isEmpty()) {
                throw new AssertionError("planner called more often than scripted");
            }
            reply = plannerScript.poll();
        } else if (!specialistScript.isEmpty()) {
            AiMessage next = specialistScript.poll();
            if (next.text() != null && next.text().startsWith(FAIL)) {
                throw failureFor(next.text());
            }
            return ChatResponse.builder().aiMessage(next).build();
        } else {
            String firstLine = system.lines().findFirst().orElse("");
            reply = envelopeJson("complete", "[" + firstLine + "] handled: " + task(lastUserText(request.messages())));
        }
        if (reply.startsWith(FAIL)) {
            throw failureFor(reply);
        }
        return ChatResponse.builder().aiMessage(AiMessage.from(reply)).build();
    }

    /** The task without the JSON format instructions LangChain4j appends for models without structured output. */
    static String task(String userText) {
        int instructions = userText.indexOf("\nYou must answer strictly");
        return (instructions < 0 ? userText : userText.substring(0, instructions)).strip();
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
