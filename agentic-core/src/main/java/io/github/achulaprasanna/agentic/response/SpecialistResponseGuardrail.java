package io.github.achulaprasanna.agentic.response;

import java.util.Set;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.TokenCountEstimator;

/**
 * LangChain4j output guardrail on every specialist: accepts a valid envelope (handing LangChain4j the parsed
 * {@link SpecialistResponse}, so LangChain4j's own parser isn't used) or asks the model to repair it. A specialist
 * that has data tools must also have called one before answering {@code complete} or {@code needs_confirmation},
 * or before a {@code needs_info} question that names records or cites evidence (such as "there are two projects
 * called Apollo"): "answers only from tool results". Otherwise it is asked to look the data up first. A plain
 * question that claims nothing about the data ("which project?") asked without any tool call gets one reminder to
 * look it up first (real models often ask for an id they could have searched for); if it asks again, the question
 * stands, since some details only the user can give. LangChain4j
 * bounds the repairs ({@code OutputGuardrailsConfig.maxRetries}) and throws when they run out; the supervisor's error
 * handler then substitutes a {@code status=error} envelope.
 *
 * <p>LangChain4j sends the repair inside the same agent call, after the system prompt, the task and the rejected
 * reply (verified in tests); nothing carries over to the specialist's next call. The repair prompt still quotes the
 * rejected reply and the expected shape, so it reads on its own.
 */
public class SpecialistResponseGuardrail implements OutputGuardrail {

    private final int maxTokens;
    private final TokenCountEstimator estimator;

    public SpecialistResponseGuardrail(int maxTokens, TokenCountEstimator estimator) {
        this.maxTokens = maxTokens;
        this.estimator = estimator;
    }

    /** LangChain4j's skill tools ({@code langchain4j-skills}): reading instructions is not looking up data. */
    static final Set<String> SKILL_TOOLS = Set.of("activate_skill", "read_skill_resource");

    /** Statuses that claim an answer from data (or a proposed change), so they must rest on a tool call. */
    static final Set<String> GROUNDED = Set.of(SpecialistResponse.Status.COMPLETE,
            SpecialistResponse.Status.NEEDS_CONFIRMATION);

    @Override
    public OutputGuardrailResult validate(OutputGuardrailRequest request) {
        OutputGuardrailResult shape = validate(request.responseFromLLM().aiMessage());
        if (!shape.isSuccess()) {
            return shape;
        }
        SpecialistResponse response = SpecialistResponses.validate(
                request.responseFromLLM().aiMessage().text(), maxTokens, estimator).response();
        ChatRequest sent = request.chatRequest();
        if (sent != null && claimsData(response) && offersDataTools(sent) && !calledDataTool(sent)) {
            return reprompt("answered '" + response.status() + "' without calling a tool", groundingPrompt(response));
        }
        if (sent != null && SpecialistResponse.Status.NEEDS_INFO.equals(response.status()) && offersDataTools(sent)
                && !calledDataTool(sent) && !reminded(sent)) {
            return reprompt("asked the user without looking anything up", LOOK_UP_FIRST);
        }
        return shape;
    }

    /** The reply states something about the data, so it must rest on a tool call. */
    static boolean claimsData(SpecialistResponse response) {
        return GROUNDED.contains(response.status())
                || (SpecialistResponse.Status.NEEDS_INFO.equals(response.status())
                        && !(response.entities().isEmpty() && response.evidence().isEmpty()));
    }

    /** The agent was offered tools that read or change data (not only skill tools). */
    static boolean offersDataTools(ChatRequest request) {
        return request.toolSpecifications() != null && request.toolSpecifications().stream()
                .anyMatch(t -> !SKILL_TOOLS.contains(t.name()));
    }

    /** In this call (a specialist starts every call fresh), a data tool returned a result. */
    static boolean calledDataTool(ChatRequest request) {
        return request.messages().stream()
                .anyMatch(m -> m instanceof ToolExecutionResultMessage r && !SKILL_TOOLS.contains(r.toolName()));
    }

    static final String LOOK_UP_FIRST = """
            You are asking the user a question without having called any of your tools. If your tools can find what \
            you are asking for (for example search by name instead of asking for an id), call them now and answer. \
            If only the user can tell you, reply again with the same question.""";

    /** The look-up reminder was already sent in this call: a second question stands. */
    static boolean reminded(ChatRequest request) {
        return request.messages().stream()
                .anyMatch(m -> m instanceof UserMessage u && u.hasSingleText() && LOOK_UP_FIRST.equals(u.singleText()));
    }

    static String groundingPrompt(SpecialistResponse rejected) {
        return """
                Your reply has status "%s", but you have not called any of your tools for this task, so it does not \
                rest on data. Never answer from memory or examples. Call the tools you need now, then reply again \
                with the JSON object, using only what the tools returned. If your tools can't answer it, reply with \
                status "cannot_handle" or "error" and say why. If you only need to ask the user something, ask it \
                with status "needs_info" and no entities or evidence."""
                .formatted(rejected.status());
    }

    @Override
    public OutputGuardrailResult validate(AiMessage responseFromLLM) {
        String text = responseFromLLM.text();
        var validation = SpecialistResponses.validate(text, maxTokens, estimator);
        if (validation.isValid()) {
            SpecialistResponse response = validation.response();
            return successWith(response.toString(), response);
        }
        String problems = String.join("; ", validation.problems());
        return reprompt("invalid " + SpecialistResponse.VERSION + ": " + problems, repairPrompt(text, problems));
    }

    static String repairPrompt(String rejected, String problems) {
        return """
                Your previous reply cannot be accepted: %s.
                Rewrite it as one JSON object with these fields, and nothing before or after it:
                %s
                Keep the facts of your previous reply; don't add new ones and don't call tools again.
                Your previous reply was:
                %s"""
                .formatted(problems, SpecialistResponses.example(), rejected == null ? "" : rejected);
    }
}
