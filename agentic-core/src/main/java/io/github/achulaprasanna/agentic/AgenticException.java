package io.github.achulaprasanna.agentic;

/** Runtime failure of a chat turn (timeout, interrupted, checked failure inside an agent). */
public class AgenticException extends RuntimeException {

    public AgenticException(String message, Throwable cause) {
        super(message, cause);
    }
}
