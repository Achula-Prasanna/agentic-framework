package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.exception.ToolErrorVisibleToLlm;

/**
 * Thrown by a tool when it cannot do what was asked and the reason is safe to show to the model (and through it,
 * to the user): "project 999 does not exist", "the date range is longer than 31 days". The message is passed to the
 * model as a structured error so it can recover or explain. Any other exception is reported to the model as a
 * generic internal error, and its details only go to the log.
 */
public class ToolFailure extends RuntimeException implements ToolErrorVisibleToLlm {

    private final String code;

    /**
     * @param code    short machine-readable reason, e.g. {@code not_found}, {@code invalid_argument}
     * @param message explanation for the model
     */
    public ToolFailure(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    @Override
    public String messageForLlm() {
        return getMessage();
    }
}
