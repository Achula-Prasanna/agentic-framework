package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.exception.ToolErrorVisibleToLlm;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LangChain4j tool-error hooks, so every tool problem goes back to the model as structured JSON
 * ({@link ToolResponses#error}) instead of failing the agent call. LangChain4j's sync defaults would rethrow
 * argument errors and hallucinated tool names; here the model gets a chance to correct itself or explain.
 *
 * <p>Only the message of a {@link ToolFailure} or of LangChain4j's {@link ToolErrorVisibleToLlm} is shown to the model. Other exceptions are reported as a generic internal
 * error; their details are logged, never sent to the model.
 */
public final class ToolErrorHandlers {

    private static final Logger LOG = LoggerFactory.getLogger(ToolErrorHandlers.class);

    private ToolErrorHandlers() {}

    public static ToolExecutionErrorHandler execution() {
        return (error, context) -> {
            String tool = toolName(context);
            if (error instanceof ToolFailure failure) {
                return ToolErrorHandlerResult.text(ToolResponses.error(failure.code(), tool, failure.getMessage(),
                        "Check the arguments, or tell the user what could not be done."));
            }
            if (error instanceof ToolErrorVisibleToLlm visible) {
                // LangChain4j's own marker for "safe to show", used e.g. by activate_skill for an unknown skill
                return ToolErrorHandlerResult.text(ToolResponses.error("tool_error", tool, visible.messageForLlm(),
                        "Check the arguments, or tell the user what could not be done."));
            }
            LOG.warn("Tool '{}' failed; the model is told it was an internal error", tool, error);
            return ToolErrorHandlerResult.text(ToolResponses.error("internal_error", tool,
                    "The tool failed because of an internal error.",
                    "Don't retry the same call. Tell the user the data could not be retrieved."));
        };
    }

    public static ToolArgumentsErrorHandler arguments() {
        return (error, context) -> {
            String tool = toolName(context);
            LOG.debug("Invalid arguments for tool '{}'", tool, error);
            return ToolErrorHandlerResult.text(ToolResponses.error("invalid_arguments", tool,
                    "The arguments could not be read: " + firstLine(error.getMessage()),
                    "Call the tool again with arguments that match its parameter schema."));
        };
    }

    public static Function<ToolExecutionRequest, ToolExecutionResultMessage> hallucinatedToolName() {
        return request -> ToolExecutionResultMessage.from(request, ToolResponses.error("unknown_tool",
                request.name(), "There is no tool named '" + request.name() + "'.",
                "Use only the tools you were given."));
    }

    private static String toolName(ToolErrorContext context) {
        return context.toolExecutionRequest() == null ? null : context.toolExecutionRequest().name();
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "invalid JSON";
        }
        String line = message.lines().findFirst().orElse(message);
        return line.length() > 200 ? line.substring(0, 200) : line;
    }
}
