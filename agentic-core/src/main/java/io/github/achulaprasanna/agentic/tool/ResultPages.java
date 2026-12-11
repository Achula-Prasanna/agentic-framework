package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tool results too large to return at once, kept for one agent call and read page by page.
 *
 * <p>A result larger than its tool's page size is cut into pages by size, without looking at its content (tool
 * results have no common shape). The model gets page 1 with a header saying how many pages there are, and reads
 * more with the {@value #TOOL_NAME} tool. {@link AgentToolProvider} creates one instance per agent call, so the
 * pages belong to the current user's call only and are discarded when it ends.
 */
final class ResultPages {

    static final String TOOL_NAME = "read_result_page";
    /** Results kept per agent call; the oldest is dropped beyond this. */
    static final int MAX_RESULTS = 5;

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final Map<String, Paged> results = new LinkedHashMap<>();
    private int nextId = 1;

    private record Paged(String tool, int tokens, List<String> pages) {}

    /** The specification of the {@value #TOOL_NAME} tool. */
    static ToolSpecification specification() {
        return ToolSpecification.builder()
                .name(TOOL_NAME)
                .description("Reads one page of a tool result that was too large to return at once. The first "
                        + "page of such a result starts with its result id and the number of pages.")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("resultId", "the result id from the first page, e.g. 'r1'")
                        .addIntegerProperty("page", "the page number, from 2 to the number of pages")
                        .required("resultId", "page")
                        .build())
                .metadata(Map.of(ToolMetadata.READ_ONLY_HINT, true))
                .build();
    }

    /** The executor of the {@value #TOOL_NAME} tool for this agent call; a page read counts against the budget. */
    ToolExecutor executor(ToolCallBudget budget) {
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                return executeWithContext(request, null).resultText();
            }

            @Override
            public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext context) {
                ToolExecutionResult refused = budget.take(TOOL_NAME);
                return refused != null ? refused : ToolExecutionResult.builder().resultText(read(request)).build();
            }
        };
    }

    /** Keeps a large result and returns its first page, with a header that explains how to read the rest. */
    synchronized String firstPage(String tool, String text, int tokens, int pageTokens) {
        List<String> pages = split(text, tokens, pageTokens);
        String id = "r" + nextId++;
        results.put(id, new Paged(tool, tokens, pages));
        if (results.size() > MAX_RESULTS) {
            results.remove(results.keySet().iterator().next());
        }
        return "[Page 1 of " + pages.size() + " of the result of " + tool + " (about " + tokens + " tokens, too "
                + "large to return at once). Result id: " + id + ". To read more, call " + TOOL_NAME + " with this "
                + "result id and a page number. If " + tool + " has filters, calling it again with narrower filters "
                + "may be quicker.]\n" + pages.get(0);
    }

    /** Executes a {@value #TOOL_NAME} call. */
    synchronized String read(ToolExecutionRequest request) {
        String resultId;
        int page;
        try {
            JsonNode args = JSON.readTree(request.arguments());
            resultId = args.path("resultId").asString("");
            page = args.path("page").asInt(0);
        } catch (RuntimeException e) {
            return ToolResponses.error("invalid_argument", TOOL_NAME, "The arguments are not valid JSON.",
                    "Call it with {\"resultId\": \"r1\", \"page\": 2}.");
        }
        Paged paged = results.get(resultId);
        if (paged == null) {
            return ToolResponses.error("not_found", TOOL_NAME, "There is no result '" + resultId + "' in this task.",
                    "Use the result id given at the top of the first page.");
        }
        if (page < 1 || page > paged.pages().size()) {
            return ToolResponses.error("invalid_argument", TOOL_NAME,
                    "Result " + resultId + " has pages 1 to " + paged.pages().size() + ".", null);
        }
        return "[Page " + page + " of " + paged.pages().size() + " of result " + resultId + " (" + paged.tool()
                + ").]\n" + paged.pages().get(page - 1);
    }

    /**
     * Cuts the text into pages of about {@code pageTokens} each. Every cut is placed at its even share of the text,
     * then moved back to the nearest line break, or space, within a fifth of a page, so lines and words stay whole
     * where possible and the number of pages is exact.
     */
    static List<String> split(String text, int tokens, int pageTokens) {
        int pageCount = Math.max(1, (int) Math.ceil((double) tokens / pageTokens));
        int pageChars = Math.max(1, text.length() / pageCount);
        List<String> pages = new ArrayList<>();
        int start = 0;
        for (int page = 1; page < pageCount; page++) {
            int target = (int) ((long) text.length() * page / pageCount);
            int end = niceCut(text, Math.max(start + 1, target - pageChars / 5), target);
            pages.add(text.substring(start, end));
            start = end;
        }
        pages.add(text.substring(start));
        return pages;
    }

    private static int niceCut(String text, int from, int to) {
        int newline = text.lastIndexOf('\n', to - 1);
        if (newline >= from) {
            return newline + 1;
        }
        int space = text.lastIndexOf(' ', to - 1);
        return space >= from ? space + 1 : to;
    }
}
