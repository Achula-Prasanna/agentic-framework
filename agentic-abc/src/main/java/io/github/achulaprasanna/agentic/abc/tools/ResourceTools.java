package io.github.achulaprasanna.agentic.abc.tools;

import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.invalid;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.json;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.month;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.notFound;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.optional;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.page;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.pageRequest;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.required;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.user;

import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.scope.AgenticScope;
import java.time.YearMonth;

/** Read tools for ABC resources and allocation. Every call runs as the current user, through the {@link ResourceGateway}. */
public class ResourceTools {

    /** Longest month range one call may cover, to keep results small. */
    static final int MAX_MONTHS = 12;

    private final ResourceGateway gateway;

    public ResourceTools(ResourceGateway gateway) {
        this.gateway = gateway;
    }

    @Tool(name = "abc_search_resources", value = """
            Finds people (resources) by name or id, role or skill. Returns id, name, role, department and skills. \
            Use it to find a person's resource id; the allocation tool needs it.""", metadata = """
            {"domainHint": "resource", "readOnlyHint": true}""")
    public String searchResources(
            @P(value = "part of the person's name or id; omit to list everyone", required = false) String text,
            @P(value = "role, e.g. 'Developer'; omit for all", required = false) String role,
            @P(value = "one skill the person must have, e.g. 'Java'; omit for all", required = false) String skill,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        var query = new ResourceGateway.ResourceQuery(optional(text), optional(role), optional(skill));
        return page(gateway.searchResources(user(scope), query, pageRequest(limit, cursor)), "Nobody matches.");
    }

    @Tool(name = "abc_get_resource_allocation", value = """
            Returns one person's capacity and allocated hours per month, with the hours per project, for a range \
            of up to 12 months.""", metadata = """
            {"domainHint": ["resource", "project"], "readOnlyHint": true}""")
    public String getResourceAllocation(
            @P("the resource id, e.g. '41003'") String resourceId,
            @P("first month (YYYY-MM)") String fromMonth,
            @P("last month (YYYY-MM), inclusive") String toMonth,
            AgenticScope scope) {
        String id = required("resourceId", resourceId);
        YearMonth from = month("fromMonth", fromMonth);
        YearMonth to = month("toMonth", toMonth);
        checkRange(from, to);
        return json(gateway.getResourceAllocation(user(scope), id, from, to).orElseThrow(() -> notFound(
                "No resource with id '" + id + "'. Use abc_search_resources to find a person's id by name.")));
    }

    @Tool(name = "abc_get_overallocated_resources", value = """
            Lists people whose allocated hours exceed their capacity, one entry per person and month, with the \
            projects they are allocated to in that month. For "who on project X is overallocated", call it for \
            the period and keep the people whose projects include X; no resource ids are needed.""", metadata = """
            {"domainHint": "resource", "readOnlyHint": true}""")
    public String getOverallocatedResources(
            @P("first month (YYYY-MM)") String fromMonth,
            @P("last month (YYYY-MM), inclusive") String toMonth,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        YearMonth from = month("fromMonth", fromMonth);
        YearMonth to = month("toMonth", toMonth);
        checkRange(from, to);
        return page(gateway.getOverallocatedResources(user(scope), from, to, pageRequest(limit, cursor)),
                "Nobody is overallocated in that period.");
    }

    private static void checkRange(YearMonth from, YearMonth to) {
        if (to.isBefore(from)) {
            throw invalid("'toMonth' must not be before 'fromMonth'");
        }
        if (from.plusMonths(MAX_MONTHS - 1).isBefore(to)) {
            throw invalid("the range may cover at most " + MAX_MONTHS + " months");
        }
    }
}
