package io.github.achulaprasanna.agentic.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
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
        assertThat(project.metadata()).isEqualTo(new ToolMetadata(Set.of("project"), true, null));
    }

    @Test
    void toolsWithoutReadOnlyHintTrueChangeDataAndCannotRunFromTheCatalog() {
        TestTools tools = new TestTools();
        ToolCatalog catalog = new ToolCatalog(List.of(beans(tools)));

        // readOnlyHint false (with destructiveHint) and a missing readOnlyHint both count as changing data
        assertThat(catalog.writeTools()).containsExactlyInAnyOrder("abc_delete_project", "abc_lookup_code");
        CatalogTool delete = catalog.tools().stream().filter(t -> t.name().equals("abc_delete_project"))
                .findFirst().orElseThrow();
        assertThat(delete.changesData()).isTrue();
        // whoever holds the catalog can't run it: its executor refuses
        assertThatThrownBy(() -> delete.executor().execute(
                        ToolExecutionRequest.builder().id("1").name("abc_delete_project")
                                .arguments("{\"projectId\":\"1\"}").build(), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("runs only through a confirmed action");
    }

    @Test
    void theWriteCapabilityIsIssuedOnceAndIsTheOnlyWayToTheRealExecutor() {
        ToolCatalog catalog = new ToolCatalog(List.of(beans(new TestTools())));
        ToolCatalog other = new ToolCatalog(List.of(beans(new TestTools())));

        WriteCapability capability = catalog.grantWriteCapability();

        assertThatThrownBy(catalog::grantWriteCapability).isInstanceOf(IllegalStateException.class);
        assertThat(catalog.writeExecutor("abc_delete_project", capability)).isNotNull();
        assertThatThrownBy(() -> catalog.writeExecutor("abc_delete_project", null))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> other.writeExecutor("abc_delete_project", capability))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> catalog.writeExecutor("abc_get_project", capability))
                .hasMessageContaining("is not a tool that changes data");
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
