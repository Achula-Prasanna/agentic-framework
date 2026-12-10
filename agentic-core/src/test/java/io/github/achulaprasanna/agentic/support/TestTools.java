package io.github.achulaprasanna.agentic.support;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.scope.AgenticScope;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tool bean written the way ABC's embedded tools are: plain LangChain4j {@code @Tool} methods whose
 * {@code metadata} attribute carries the framework tags.
 */
public class TestTools {

    /** Each call as "tool:argument:userId". */
    public final List<String> calls = new CopyOnWriteArrayList<>();

    @Tool(name = "abc_get_project", value = "Returns one project by id.", metadata = """
            {"abc.domain": "project", "abc.tags": ["status"], "abc.sideEffect": "READ"}""")
    public String getProject(@P("the project id") String projectId, AgenticScope scope) {
        RequestContext ctx = scope == null ? null : scope.readState(RequestContext.SCOPE_KEY, null);
        calls.add("abc_get_project:" + projectId + ":" + (ctx == null ? "?" : ctx.user().userId()));
        if (projectId.equals("999")) {
            throw new ToolFailure("not_found", "Project 999 does not exist.");
        }
        if (projectId.equals("boom")) {
            throw new IllegalStateException("ORA-00942: table or view does not exist (secret internals)");
        }
        return "{\"id\":\"" + projectId + "\",\"name\":\"Apollo\",\"health\":\"red\"}";
    }

    @Tool(name = "abc_get_project_report", value = "Returns the full project report.", metadata = """
            {"abc.domain": "project", "abc.tags": ["report"], "abc.sideEffect": "READ", "abc.maxResultTokens": 20}""")
    public String getProjectReport(@P("the project id") String projectId) {
        calls.add("abc_get_project_report:" + projectId);
        return "line of a very long project report. ".repeat(50);
    }

    @Tool(name = "abc_search_timesheets", value = "Searches time sheets.", metadata = """
            {"abc.domain": "timesheet", "abc.sideEffect": "READ"}""")
    public String searchTimesheets(@P("period, e.g. 2026-W49") String period) {
        calls.add("abc_search_timesheets:" + period);
        return "[]";
    }

    @Tool(name = "abc_delete_project", value = "Deletes a project.", metadata = """
            {"abc.domain": "project", "abc.sideEffect": "WRITE"}""")
    public String deleteProject(@P("the project id") String projectId) {
        throw new AssertionError("WRITE tools must never be exposed in Phase 2");
    }

    @Tool(name = "abc_lookup_code", value = "Looks up a code. Declares no side effect.", metadata = """
            {"abc.domain": "project"}""")
    public String lookupCode(@P("code") String code) {
        throw new AssertionError("tools without a side effect are treated as WRITE");
    }

    @Tool(name = "abc_untagged_lookup", value = "A read-only tool nobody selects.", metadata = """
            {"abc.sideEffect": "READ"}""")
    public String untagged(@P("q") String q) {
        return "nothing";
    }
}
