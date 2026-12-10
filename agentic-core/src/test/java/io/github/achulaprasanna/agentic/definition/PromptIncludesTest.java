package io.github.achulaprasanna.agentic.definition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PromptIncludesTest {

    private static PromptIncludes includes(Map<String, String> fragments) {
        return new PromptIncludes(name -> Optional.ofNullable(fragments.get(name)));
    }

    @Test
    void replacesIncludesIncludingNestedAndWhitespaceVariants() {
        var inc = includes(Map.of("a", "A {{ include : b }}", "b", "B"));
        assertThat(inc.resolve("x {{include: a}} y {{include:b}}", "f.md")).isEqualTo("x A B y B");
    }

    @Test
    void leavesTextWithoutIncludesUntouched() {
        assertThat(includes(Map.of()).resolve("no includes, $1 \\ fine", "f.md")).isEqualTo("no includes, $1 \\ fine");
    }

    @Test
    void fragmentContentIsInsertedLiterally() {
        var inc = includes(Map.of("money", "costs $5 \\ each"));
        assertThat(inc.resolve("{{include: money}}", "f.md")).isEqualTo("costs $5 \\ each");
    }

    @Test
    void unknownFragmentFailsNamingFileAndFragment() {
        assertThatThrownBy(() -> includes(Map.of()).resolve("{{include: missing}}", "agents/x.md"))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("agents/x.md")
                .hasMessageContaining("unknown prompt fragment 'missing'");
    }

    @Test
    void cycleFails() {
        var inc = includes(Map.of("a", "{{include: b}}", "b", "{{include: a}}"));
        assertThatThrownBy(() -> inc.resolve("{{include: a}}", "agents/x.md")).hasMessageContaining("include cycle");
    }
}
