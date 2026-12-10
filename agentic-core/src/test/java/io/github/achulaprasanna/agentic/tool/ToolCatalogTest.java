package io.github.achulaprasanna.agentic.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.support.TestTools;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class ToolCatalogTest {

    static BeanToolSource beans(Object... toolBeans) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        for (int i = 0; i < toolBeans.length; i++) {
            factory.addBean("tools" + i, toolBeans[i]);
        }
        return new BeanToolSource(factory);
    }

    static ToolSource source(String name, String... toolNamesAndMetadata) {
        Map<ToolSpecification, ToolExecutor> tools = new LinkedHashMap<>();
        for (int i = 0; i < toolNamesAndMetadata.length; i += 2) {
            tools.put(
                    ToolSpecification.builder()
                            .name(toolNamesAndMetadata[i])
                            .description("d")
                            .metadata(Map.of(ToolMetadata.SIDE_EFFECT, toolNamesAndMetadata[i + 1]))
                            .build(),
                    (request, memoryId) -> "ok");
        }
        return new ToolSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Map<ToolSpecification, ToolExecutor> tools() {
                return tools;
            }
        };
    }

    @Test
    void readsTagsFromTheToolAnnotationMetadata() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));

        CatalogTool project = catalog.tools().stream()
                .filter(t -> t.name().equals("abc_get_project")).findFirst().orElseThrow();
        assertThat(project.source()).isEqualTo("spring-beans");
        assertThat(project.metadata().domain()).isEqualTo("project");
        assertThat(project.metadata().tags()).containsExactly("status");
        assertThat(project.metadata().sideEffect()).isEqualTo(ToolSideEffect.READ);

        CatalogTool report = catalog.tools().stream()
                .filter(t -> t.name().equals("abc_get_project_report")).findFirst().orElseThrow();
        assertThat(report.metadata().maxResultTokens()).isEqualTo(20);
    }

    @Test
    void writeToolsAndToolsWithoutASideEffectAreLeftOut() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));

        assertThat(catalog.tools()).extracting(CatalogTool::name)
                .containsExactlyInAnyOrder("abc_get_project", "abc_get_project_report", "abc_search_timesheets",
                        "abc_untagged_lookup");
        assertThat(catalog.excludedWriteTools()).containsExactlyInAnyOrder("abc_delete_project", "abc_lookup_code");
    }

    @Test
    void duplicateNamesAcrossSourcesFailNamingBothSources() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(source("a", "abc_x", "READ"), source("b", "abc_x", "READ"))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'abc_x' is defined twice: by a and by b");
    }

    @Test
    void namesMustBeValidForEveryLlmApi() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(source("a", "project.get", "READ"))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'project.get' (a): name must match");
    }

    @Test
    void malformedMetadataFailsNamingTheTool() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(source("a", "abc_x", "MAYBE"))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'abc_x' (a): abc.sideEffect must be READ or WRITE, was 'MAYBE'");
    }

    @Test
    void selectionsMatchByDomainTagsAndNamePattern() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));

        assertThat(names(catalog, new ToolSelection(List.of(new ToolCriterion("project", null, null)), null, false)))
                .containsExactly("abc_get_project", "abc_get_project_report");
        assertThat(names(catalog, new ToolSelection(
                        List.of(new ToolCriterion(null, Set.of("REPORT", "nothing"), null)), null, false)))
                .containsExactly("abc_get_project_report");
        assertThat(names(catalog, new ToolSelection(
                        List.of(new ToolCriterion(null, null, "abc_*_timesheets")), null, false)))
                .containsExactly("abc_search_timesheets");
        // every field of one criterion must match; criteria in 'include' are alternatives
        assertThat(names(catalog, new ToolSelection(
                        List.of(new ToolCriterion("project", Set.of("status"), null),
                                new ToolCriterion("timesheet", null, null)),
                        List.of(), false)))
                .containsExactly("abc_get_project", "abc_search_timesheets");
        assertThat(names(catalog, new ToolSelection(
                        List.of(new ToolCriterion("project", null, null)),
                        List.of(new ToolCriterion(null, null, "abc_get_project_rep*")),
                        false)))
                .containsExactly("abc_get_project");
    }

    @Test
    void aCriterionNeedsAtLeastOneField() {
        assertThatThrownBy(() -> new ToolCriterion(" ", Set.of(), null))
                .hasMessageContaining("at least one of 'domain', 'tags' or 'name'");
        assertThatThrownBy(() -> new ToolSelection(List.of(), List.of(), false))
                .hasMessageContaining("'tools.include' needs at least one criterion");
    }

    @Test
    void namePatternTreatsOnlyTheStarAsSpecial() {
        assertThat(ToolCriterion.namePattern("abc_get.*").matcher("abc_get.x").matches()).isTrue();
        assertThat(ToolCriterion.namePattern("abc_get.*").matcher("abc_getXx").matches()).isFalse();
        assertThat(ToolCriterion.namePattern("*").matcher("anything").matches()).isTrue();
    }

    private static List<String> names(ToolCatalog catalog, ToolSelection selection) {
        return catalog.select(selection).stream().map(CatalogTool::name).toList();
    }
}
