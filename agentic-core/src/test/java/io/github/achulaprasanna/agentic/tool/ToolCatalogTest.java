package io.github.achulaprasanna.agentic.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import io.github.achulaprasanna.agentic.definition.DefinitionException;
import io.github.achulaprasanna.agentic.support.TestTools;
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

    /** A source of tools given as name → metadata, as an MCP server or a host runtime would supply them. */
    static ToolSource source(String name, Map<String, Map<String, Object>> toolMetadata) {
        Map<ToolSpecification, ToolExecutor> tools = new LinkedHashMap<>();
        toolMetadata.forEach((tool, metadata) -> tools.put(
                ToolSpecification.builder().name(tool).description("d").metadata(metadata).build(),
                (request, memoryId) -> "ok"));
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

    private static Map<String, Object> readOnly(Object domainHint) {
        return Map.of(ToolMetadata.DOMAIN_HINT, domainHint, ToolMetadata.READ_ONLY_HINT, true);
    }

    @Test
    void readsDomainHintAndReadOnlyHintFromTheToolAnnotationMetadata() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));

        CatalogTool project = catalog.tools().stream()
                .filter(t -> t.name().equals("abc_get_project")).findFirst().orElseThrow();
        assertThat(project.source()).isEqualTo("spring-beans");
        assertThat(project.metadata()).isEqualTo(new ToolMetadata(Set.of("project"), true));
    }

    @Test
    void onlyToolsWithReadOnlyHintTrueAreAdmitted() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));

        assertThat(catalog.tools()).extracting(CatalogTool::name)
                .containsExactlyInAnyOrder("abc_get_project", "abc_get_project_report", "abc_search_timesheets",
                        "abc_untagged_lookup");
        // readOnlyHint false (with destructiveHint) and a missing readOnlyHint are both left out
        assertThat(catalog.notReadOnlyTools()).containsExactlyInAnyOrder("abc_delete_project", "abc_lookup_code");
    }

    @Test
    void aToolWithSeveralDomainsReachesEveryAgentServingOneOfThem() {
        ToolCatalog catalog = new ToolCatalog(List.of(source("host", Map.of(
                "allocation", readOnly(List.of("Resource", "project")),
                "project_only", readOnly("project"),
                "budget_only", readOnly("budget"),
                "no_domain", Map.of(ToolMetadata.READ_ONLY_HINT, true)))));

        assertThat(names(catalog, List.of("project"))).containsExactly("allocation", "project_only");
        assertThat(names(catalog, List.of("RESOURCE"))).containsExactly("allocation");
        assertThat(names(catalog, List.of("resource", "budget"))).containsExactly("allocation", "budget_only");
        assertThat(names(catalog, List.of("hr"))).isEmpty();
    }

    @Test
    void mcpStyleHintsPassThroughUnused() {
        ToolCatalog catalog = new ToolCatalog(List.of(source("mcp", Map.of("lookup", Map.of(
                ToolMetadata.DOMAIN_HINT, "project", ToolMetadata.READ_ONLY_HINT, true,
                "idempotentHint", true, "openWorldHint", false, "title-annotation", "Lookup")))));

        assertThat(names(catalog, List.of("project"))).containsExactly("lookup");
    }

    @Test
    void duplicateNamesAcrossSourcesFailNamingBothSources() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(
                        source("a", Map.of("abc_x", readOnly("project"))),
                        source("b", Map.of("abc_x", readOnly("project"))))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'abc_x' is defined twice: by a and by b");
    }

    @Test
    void namesMustBeValidForEveryLlmApi() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(source("a", Map.of("project.get", readOnly("project"))))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'project.get' (a): name must match");
    }

    @Test
    void malformedHintsFailNamingTheTool() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(source("a", Map.of(
                        "abc_x", Map.of(ToolMetadata.DOMAIN_HINT, 42, ToolMetadata.READ_ONLY_HINT, "yes"))))))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("tool 'abc_x' (a): domainHint must be a domain or a list of domains")
                .hasMessageContaining("tool 'abc_x' (a): readOnlyHint must be true or false");
    }

    private static List<String> names(ToolCatalog catalog, List<String> domains) {
        return catalog.select(domains).stream().map(CatalogTool::name).toList();
    }
}
