package io.github.achulaprasanna.agentic.response;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.Status;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LangChain4j output guardrail on every specialist. It hands LangChain4j the parsed {@link SpecialistResponse}, so
 * LangChain4j's own parser is not used, and it applies two kinds of rules:
 *
 * <ol>
 *   <li><b>Shape.</b> A reply that can't be read ({@link SpecialistResponses#read}) is sent back once with a repair
 *       prompt. If the repaired reply still can't be read, it is accepted as plain findings, so a correct answer in
 *       the wrong format still reaches the supervisor.
 *   <li><b>Grounding</b> ("answer only from tool results"), for a specialist that has data tools:
 *       <ul>
 *         <li>{@code complete} or {@code needs_confirmation}, or a {@code needs_info} that names records or cites
 *             evidence, without any data-tool call in this call: sent back to look the data up. If it never does,
 *             LangChain4j's retry limit ends the specialist's part as an error, never as invented data.
 *         <li>A plain {@code needs_info} question without any data-tool call: one reminder to look it up first. If
 *             it asks again, the question stands, since some details only the user can give.
 *       </ul>
 * </ol>
 *
 * <p>LangChain4j sends each repair inside the same agent call, after the rejected reply; nothing carries over to the
 * specialist's next call, and nothing reaches the conversation memory.
 */
public class SpecialistResponseGuardrail implements OutputGuardrail {

    private static final Logger LOG = LoggerFactory.getLogger(SpecialistResponseGuardrail.class);

    /** LangChain4j's skill tools ({@code langchain4j-skills}): reading instructions is not looking up data. */
    static final Set<String> SKILL_TOOLS = Set.of("activate_skill", "read_skill_resource");

    /** Statuses that state something found in the data (or a proposed change), so they must rest on a tool call. */
    static final Set<String> GROUNDED = Set.of(Status.COMPLETE, Status.NEEDS_CONFIRMATION);

    static final String REPAIR_PROMPT_START = "Your previous reply cannot be read:";

    static final String LOOK_UP_FIRST = """
            You are asking the user a question without having called any of your tools. If your tools can find \
            what you are asking for (for example, search by name instead of asking for an id), call them now and \
            reply again. If only the user can tell you, reply again with the same question.""";

    private final int maxTokens;
    private final TokenCountEstimator estimator;

    public SpecialistResponseGuardrail(int maxTokens, TokenCountEstimator estimator) {
        this.maxTokens = maxTokens;
        this.estimator = estimator;
    }

    @Override
    public OutputGuardrailResult validate(OutputGuardrailRequest request) {
        String text = request.responseFromLLM().aiMessage().text();
        ChatRequest sent = request.chatRequest();
        List<ChatMessage> messages = sent == null ? List.of() : sent.messages();

        SpecialistResponses.Reading reading = SpecialistResponses.read(text, maxTokens, estimator);
        SpecialistResponse response = reading.response();
        if (!reading.isValid()) {
            if (!sentBefore(messages, REPAIR_PROMPT_START)) {
                return reprompt("unreadable reply: " + String.join("; ", reading.problems()),
                        repairPrompt(text, reading.problems()));
            }
            if (response == null) {
                LOG.warn("A specialist reply stayed unreadable after its repair; using it as plain findings");
                response = SpecialistResponses.fromPlainText(text);
            }
        }

        if (sent != null && offersDataTools(sent) && !calledDataTool(messages)) {
            if (claimsData(response)) {
                return reprompt("'" + response.status() + "' without calling a tool", groundingPrompt(response));
            }
            if (Status.NEEDS_INFO.equals(response.status()) && !sentBefore(messages, LOOK_UP_FIRST)) {
                return reprompt("asked the user without looking anything up", LOOK_UP_FIRST);
            }
        }
        return successWith(response.toString(), response);
    }

    /** Without the request (no conversation to inspect): shape only, with a repair for an unreadable reply. */
    @Override
    public OutputGuardrailResult validate(AiMessage responseFromLLM) {
        String text = responseFromLLM.text();
        SpecialistResponses.Reading reading = SpecialistResponses.read(text, maxTokens, estimator);
        if (reading.isValid()) {
            return successWith(reading.response().toString(), reading.response());
        }
        return reprompt("unreadable reply: " + String.join("; ", reading.problems()),
                repairPrompt(text, reading.problems()));
    }

    /** The reply states something about the data, so it must rest on a tool call. */
    static boolean claimsData(SpecialistResponse response) {
        return GROUNDED.contains(response.status())
                || (Status.NEEDS_INFO.equals(response.status())
                        && !(response.entities().isEmpty() && response.evidence().isEmpty()));
    }

    /** The agent was offered tools that read or change data (not only skill tools). */
    static boolean offersDataTools(ChatRequest request) {
        return request.toolSpecifications() != null && request.toolSpecifications().stream()
                .anyMatch(t -> !SKILL_TOOLS.contains(t.name()));
    }

    /** In this call (a specialist starts every call fresh), a data tool returned a result. */
    static boolean calledDataTool(List<ChatMessage> messages) {
        return messages.stream()
                .anyMatch(m -> m instanceof ToolExecutionResultMessage r && !SKILL_TOOLS.contains(r.toolName()));
    }

    /** This call already contains a prompt of ours starting with {@code start}. */
    static boolean sentBefore(List<ChatMessage> messages, String start) {
        return messages.stream()
                .anyMatch(m -> m instanceof UserMessage u && u.hasSingleText() && u.singleText().startsWith(start));
    }

    static String groundingPrompt(SpecialistResponse rejected) {
        return """
                Your reply has status "%s", but you have not called any of your tools for this brief, so it does \
                not rest on data. Never answer from memory or examples. Call the tools you need now, then reply \
                again using only what they return. If your tools can't help, reply with status "cannot_handle" or \
                "error" and say why. If you only need to ask the user something, ask it with status "needs_info" \
                and no entities or evidence."""
                .formatted(rejected.status());
    }

    static String repairPrompt(String rejected, List<String> problems) {
        return """
                %s %s.
                Reply again with one JSON object with these fields, and nothing else:
                %s
                "status" and "findings" are required. Keep every fact of your previous reply; don't add new ones and \
                don't call tools again.
                Your previous reply was:
                %s"""
                .formatted(REPAIR_PROMPT_START, String.join("; ", problems), SpecialistResponses.example(),
                        rejected == null ? "" : rejected);
    }
}
