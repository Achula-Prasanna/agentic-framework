package io.github.achulaprasanna.agentic.execution;

import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RetriableException;
import dev.langchain4j.exception.UnresolvedModelServerException;
import io.github.achulaprasanna.agentic.AgenticException;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.HashSet;
import java.util.Set;

/**
 * A turn failed. Nothing of it was recorded in the conversation, the conversation is free for the next message, and
 * {@link #reason()} says what kind of failure it was so the host can word it for the user. The original exception is
 * the cause.
 */
public class TurnFailedException extends AgenticException {

    public enum Reason {
        /** A model call failed: unreachable, timed out, rate limited, a server error (from the model or the AI proxy). */
        MODEL_UNAVAILABLE,
        /** The model or the AI proxy refused the request (e.g. a content filter). */
        MODEL_REFUSED,
        /** The model's answer stayed unusable after the repairs the framework asks for (e.g. an invalid plan). */
        INVALID_MODEL_OUTPUT,
        /** Anything else: a bug or an unexpected failure in the framework, a tool or the host. */
        INTERNAL
    }

    private final Reason reason;

    public TurnFailedException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    /** Classifies a failure by its cause chain; a {@code TurnFailedException} in it is kept as it is. */
    public static TurnFailedException of(String conversationId, Throwable error) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof TurnFailedException f) {
                return f;
            }
            Reason reason = reasonOf(t);
            if (reason != null) {
                return new TurnFailedException(reason, describe(reason, conversationId) + ": " + t.getMessage(), error);
            }
        }
        return new TurnFailedException(Reason.INTERNAL, describe(Reason.INTERNAL, conversationId), error);
    }

    private static Reason reasonOf(Throwable t) {
        if (t instanceof ContentFilteredException) {
            return Reason.MODEL_REFUSED;
        }
        if (t instanceof InvalidModelOutputException) {
            return Reason.INVALID_MODEL_OUTPUT;
        }
        if (t instanceof RetriableException
                || t instanceof HttpException
                || t instanceof AuthenticationException
                || t instanceof ModelNotFoundException
                || t instanceof UnresolvedModelServerException
                || t instanceof HttpTimeoutException
                || t instanceof IOException) {
            return Reason.MODEL_UNAVAILABLE;
        }
        return null;
    }

    private static String describe(Reason reason, String conversationId) {
        String what = switch (reason) {
            case MODEL_UNAVAILABLE -> "a model call failed";
            case MODEL_REFUSED -> "the model refused the request";
            case INVALID_MODEL_OUTPUT -> "the model's answer stayed unusable";
            case INTERNAL -> "the turn failed";
        };
        return what + " (conversation " + conversationId + ")";
    }

    /** Thrown when a model's output stayed unusable after the framework's repairs. */
    public static class InvalidModelOutputException extends RuntimeException {
        public InvalidModelOutputException(String message) {
            super(message);
        }
    }
}
