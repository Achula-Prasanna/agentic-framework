package io.github.achulaprasanna.agentic.response;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.TokenCountEstimator;

/**
 * LangChain4j output guardrail on every specialist: accepts a valid envelope (handing LangChain4j the parsed
 * {@link SpecialistResponse}, so LangChain4j's own parser isn't used) or asks the model to repair it. LangChain4j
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
