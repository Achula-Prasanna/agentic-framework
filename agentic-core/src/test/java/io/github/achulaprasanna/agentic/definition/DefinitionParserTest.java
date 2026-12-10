package io.github.achulaprasanna.agentic.definition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.tool.ToolCriterion;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DefinitionParserTest {

    private final DefinitionParser parser =
            new DefinitionParser(new PromptIncludes(name -> Optional.ofNullable(Map.of(
                    "no-data", "Live data is not connected.",
                    "outer", "outer {{include: no-data}}",
                    "skills-preamble", "SKILLS PREAMBLE",
                    "specialist-response", "ENVELOPE RULES").get(name))));

    @Test
    void parsesMarkdownFrontMatterAndBody() {
        String md = """
                ---
                id: project-specialist
                type: specialist
                description: >
                  Answers questions about projects.
                  Not for time sheets.
                model: default
                outputKey: projectAnswer
                ---
                # Role
                You are the Project specialist.
                {{include: no-data}}
                """;

        AgentDefinition d = parser.parse("project-specialist.md", md, "classpath:/agents/project-specialist.md");

        assertThat(d.id()).isEqualTo("project-specialist");
        assertThat(d.type()).isEqualTo(AgentType.SPECIALIST);
        assertThat(d.description()).isEqualTo("Answers questions about projects. Not for time sheets.");
        assertThat(d.model()).isEqualTo("default");
        assertThat(d.outputKey()).isEqualTo("projectAnswer");
        assertThat(d.handler()).isNull();
        assertThat(d.systemPrompt())
                .startsWith("# Role")
                .contains("You are the Project specialist.")
                .endsWith("Live data is not connected.\n\nENVELOPE RULES"); // every specialist gets the envelope rules
        assertThat(d.origin()).isEqualTo("classpath:/agents/project-specialist.md");
    }

    @Test
    void parsesJson() {
        String json = """
                {"id": "time-specialist", "type": "specialist", "description": "Time sheets.",
                 "model": "fast", "systemPrompt": "You are the Time specialist. {{include: outer}}"}
                """;

        AgentDefinition d = parser.parse("time.json", json, "classpath:/agents/time.json");

        assertThat(d.id()).isEqualTo("time-specialist");
        assertThat(d.model()).isEqualTo("fast");
        assertThat(d.systemPrompt()).isEqualTo("You are the Time specialist. outer Live data is not connected.\n\nENVELOPE RULES");
    }

    @Test
    void markdownAndJsonProduceTheSameRecord() {
        AgentDefinition md = parser.parse("a.md", """
                ---
                id: a
                type: custom
                description: d
                handler: bean
                ---
                """, "x");
        AgentDefinition json = parser.parse(
                "a.json", "{\"id\":\"a\",\"type\":\"custom\",\"description\":\"d\",\"handler\":\"bean\"}", "x");
        // same definition; only the hash of the file content differs
        assertThat(md.contentHash()).isNotEqualTo(json.contentHash()).hasSize(12);
        assertThat(md.withContentHash(null)).isEqualTo(json.withContentHash(null));
    }

    @Test
    void typeIsCaseInsensitive() {
        AgentDefinition d = parser.parse("s.md", "---\nid: s\ntype: Supervisor\nmodel: m\n---\nbody\n", "s.md");
        assertThat(d.isSupervisor()).isTrue();
    }

    @Test
    void rejectsUnknownFieldNamingTheFile() {
        assertThatThrownBy(() -> parser.parse("x.md", "---\nid: x\ntype: specialist\nprompt: hi\n---\n", "agents/x.md"))
                .isInstanceOf(DefinitionException.class)
                .hasMessageContaining("agents/x.md")
                .hasMessageContaining("unknown field(s) [prompt]");
    }

    @Test
    void rejectsUnknownType() {
        assertThatThrownBy(() -> parser.parse("x.json", "{\"id\":\"x\",\"type\":\"router\"}", "agents/x.json"))
                .hasMessageContaining("agents/x.json")
                .hasMessageContaining("unknown type 'router'");
    }

    @Test
    void rejectsMissingFrontMatter() {
        assertThatThrownBy(() -> parser.parse("x.md", "# just a prompt", "agents/x.md"))
                .hasMessageContaining("agents/x.md")
                .hasMessageContaining("missing YAML front matter");
    }

    @Test
    void rejectsUnclosedFrontMatter() {
        assertThatThrownBy(() -> parser.parse("x.md", "---\nid: x\ntype: specialist\n", "agents/x.md"))
                .hasMessageContaining("not closed");
    }

    @Test
    void rejectsMalformedJson() {
        assertThatThrownBy(() -> parser.parse("x.json", "{\"id\": ", "agents/x.json"))
                .hasMessageContaining("agents/x.json")
                .hasMessageContaining("cannot parse JSON");
    }

    @Test
    void rejectsNonStringField() {
        assertThatThrownBy(() -> parser.parse("x.json", "{\"id\": 5, \"type\": \"custom\"}", "agents/x.json"))
                .hasMessageContaining("field 'id' must be a string");
    }

    @Test
    void rejectsUnsupportedExtension() {
        assertThatThrownBy(() -> parser.parse("x.yaml", "id: x", "agents/x.yaml"))
                .hasMessageContaining("unsupported file type");
    }

    @Test
    void parsesToolSelectorsAndLimits() {
        String md = """
                ---
                id: timesheet-specialist
                type: specialist
                description: Time sheets.
                tools:
                  include:
                    - domain: Timesheet
                    - tags: approval
                    - tags: [missing, late]
                  exclude:
                    - name: "abc_*_audit"
                  search: true
                limits:
                  maxToolCalls: 3
                ---
                Body.
                """;

        AgentDefinition d = parser.parse("t.md", md, "agents/t.md");

        assertThat(d.tools().include()).containsExactly(
                new ToolCriterion("timesheet", null, null),
                new ToolCriterion(null, Set.of("approval"), null),
                new ToolCriterion(null, Set.of("missing", "late"), null));
        assertThat(d.tools().exclude()).containsExactly(new ToolCriterion(null, null, "abc_*_audit"));
        assertThat(d.tools().search()).isTrue();
        assertThat(d.maxToolCalls()).isEqualTo(3);
    }

    @Test
    void rejectsMalformedToolSections() {
        assertThatThrownBy(() -> parse("tools:\n  include:\n    - domain: project\n  includes: []"))
                .hasMessageContaining("agents/t.md: unknown field(s) [includes] in 'tools'");
        assertThatThrownBy(() -> parse("tools:\n  include:\n    - tool: abc_get_project"))
                .hasMessageContaining("unknown field(s) [tool] in 'tools.include entry'");
        assertThatThrownBy(() -> parse("tools:\n  exclude:\n    - name: x"))
                .hasMessageContaining("'tools.include' needs at least one criterion");
        assertThatThrownBy(() -> parse("tools:\n  include: project"))
                .hasMessageContaining("'tools.include' must be a list of criteria");
        assertThatThrownBy(() -> parse("limits:\n  maxToolCalls: 0"))
                .hasMessageContaining("'limits.maxToolCalls' must be a whole number >= 1");
    }

    private AgentDefinition parse(String frontMatter) {
        return parser.parse("t.md", "---\nid: t\ntype: specialist\ndescription: d\n" + frontMatter + "\n---\nBody.\n",
                "agents/t.md");
    }

    @Test
    void parsesSkillsAndAppendsTheSkillsPreamble() {
        AgentDefinition d = parse("skills: [alpha-rules, beta-rules, alpha-rules]");
        assertThat(d.skills()).containsExactly("alpha-rules", "beta-rules");
        assertThat(d.systemPrompt()).isEqualTo("Body.\n\nENVELOPE RULES\n\nSKILLS PREAMBLE");

        assertThat(parse("skills: alpha-rules").skills()).containsExactly("alpha-rules");
        assertThat(parse("model: default").skills()).isEmpty();
        assertThatThrownBy(() -> parse("skills: {a: b}"))
                .hasMessageContaining("agents/t.md: 'skills' must be a skill name or a list of skill names");
    }
}
