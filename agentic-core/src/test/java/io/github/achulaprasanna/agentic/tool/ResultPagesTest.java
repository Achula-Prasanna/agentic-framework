package io.github.achulaprasanna.agentic.tool;

import static org.assertj.core.api.Assertions.assertThat;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ResultPagesTest {

    private static final String TEXT = IntStream.rangeClosed(1, 100)
            .mapToObj(i -> "line " + i + " of a large result")
            .collect(Collectors.joining("\n"));

    private static ToolExecutionRequest read(String resultId, int page) {
        return ToolExecutionRequest.builder().name(ResultPages.TOOL_NAME)
                .arguments("{\"resultId\": \"" + resultId + "\", \"page\": " + page + "}").build();
    }

    @Test
    void pagesKeepTheWholeTextAndCutAtLineBreaks() {
        List<String> pages = ResultPages.split(TEXT, 1000, 250);

        assertThat(pages).hasSize(4);
        assertThat(String.join("", pages)).isEqualTo(TEXT);
        assertThat(pages.subList(0, 3)).allSatisfy(p -> assertThat(p).endsWith("\n"));
    }

    @Test
    void theFirstPageSaysHowToReadTheRest() {
        var pages = new ResultPages();

        String first = pages.firstPage("get_report", TEXT, 1000, 250);

        assertThat(first).startsWith("[Page 1 of 4 of the result of get_report (about 1000 tokens, too large to "
                + "return at once). Result id: r1. To read more, call read_result_page")
                .contains("line 1 of a large result").doesNotContain("line 100 ");
        assertThat(pages.read(read("r1", 4))).startsWith("[Page 4 of 4 of result r1 (get_report).]")
                .endsWith("line 100 of a large result");
        assertThat(pages.read(read("r1", 5))).contains("\"code\":\"invalid_argument\"").contains("pages 1 to 4");
        assertThat(pages.read(read("r2", 2))).contains("\"code\":\"not_found\"");
    }

    @Test
    void onlyTheLatestResultsOfACallAreKept() {
        var pages = new ResultPages();
        for (int i = 0; i <= ResultPages.MAX_RESULTS; i++) {
            pages.firstPage("t", TEXT, 1000, 250);
        }

        assertThat(pages.read(read("r1", 2))).contains("\"code\":\"not_found\"");
        assertThat(pages.read(read("r" + (ResultPages.MAX_RESULTS + 1), 2))).startsWith("[Page 2 of 4");
    }

    @Test
    void aToolCanSetItsOwnPageSize() {
        ToolSpecification big = ToolSpecification.builder().name("get_full_project")
                .metadata(Map.of("readOnlyHint", true, "maxResultTokens", 6000)).build();
        ToolSpecification broken = ToolSpecification.builder().name("get_other")
                .metadata(Map.of("maxResultTokens", "lots")).build();
        List<String> problems = new java.util.ArrayList<>();

        assertThat(ToolMetadata.from(big, "test", problems).maxResultTokens()).isEqualTo(6000);
        assertThat(ToolMetadata.from(broken, "test", problems).maxResultTokens()).isNull();
        assertThat(problems).containsExactly("tool 'get_other' (test): maxResultTokens must be a positive whole number");

        ToolExecutor none = (request, memoryId) -> "";
        var runtimeDefault = new ToolSettings(2000, 5).maxResultTokens();
        assertThat(new CatalogTool(big, none, "test", new ToolMetadata(Set.of(), true, 6000)).metadata()
                .maxResultTokens()).isEqualTo(6000);
        assertThat(runtimeDefault).isEqualTo(2000);
    }
}
