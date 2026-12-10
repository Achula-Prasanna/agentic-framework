package io.github.achulaprasanna.agentic.abc.gateway;

import io.github.achulaprasanna.agentic.context.UserContext;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

/** Read access to ABC resources and their allocation. Every call runs as {@code user} (see {@link ProjectGateway}). */
public interface ResourceGateway {

    Page<ResourceSummary> searchResources(UserContext user, ResourceQuery query, PageRequest page);

    /** Allocation per month from {@code from} to {@code to}, inclusive. Empty if the resource doesn't exist. */
    Optional<ResourceAllocation> getResourceAllocation(UserContext user, String resourceId, YearMonth from,
            YearMonth to);

    /** One entry per resource and month in which allocated hours exceed capacity, from {@code from} to {@code to}. */
    Page<OverallocatedResource> getOverallocatedResources(UserContext user, YearMonth from, YearMonth to,
            PageRequest page);

    /**
     * @param text  matched against name and id, case-insensitive; {@code null} for all
     * @param role  exact role, case-insensitive; {@code null} for all
     * @param skill one skill the resource must have, case-insensitive; {@code null} for all
     */
    record ResourceQuery(String text, String role, String skill) {}

    record ResourceSummary(String id, String name, String role, String department, List<String> skills) {}

    record ResourceAllocation(String resourceId, String resourceName, List<MonthlyAllocation> months) {}

    record MonthlyAllocation(YearMonth month, double capacityHours, double allocatedHours,
            List<ProjectAllocation> projects) {}

    record ProjectAllocation(String projectId, String projectName, double hours) {}

    record OverallocatedResource(
            String resourceId,
            String resourceName,
            YearMonth month,
            double capacityHours,
            double allocatedHours,
            List<ProjectAllocation> projects) {}
}
