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
            {"domainHint": "project", "readOnlyHint": true}""")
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
            {"domainHint": "reporting", "readOnlyHint": true}""")
    public String getProjectReport(@P("the project id") String projectId) {
        calls.add("abc_get_project_report:" + projectId);
        return "line of a very long project report. ".repeat(50);
    }

    @Tool(name = "abc_search_timesheets", value = "Searches time sheets.", metadata = """
            {"domainHint": "timesheet", "readOnlyHint": true}""")
    public String searchTimesheets(@P("period, e.g. 2026-W49") String period) {
        calls.add("abc_search_timesheets:" + period);
        return "[]";
    }

    @Tool(name = "abc_delete_project", value = "Deletes a project.", metadata = """
            {"domainHint": "project", "readOnlyHint": false, "destructiveHint": true}""")
    public String deleteProject(@P("the project id") String projectId) {
        throw new AssertionError("tools that are not read-only must never be exposed in Phase 2");
    }

    @Tool(name = "abc_lookup_code", value = "Looks up a code. Declares no readOnlyHint.", metadata = """
            {"domainHint": "project"}""")
    public String lookupCode(@P("code") String code) {
        throw new AssertionError("tools without readOnlyHint are treated as not read-only");
    }

    @Tool(name = "abc_untagged_lookup", value = "A read-only tool nobody selects.", metadata = """
            {"readOnlyHint": true}""")
    public String untagged(@P("q") String q) {
        return "nothing";
    }
}
