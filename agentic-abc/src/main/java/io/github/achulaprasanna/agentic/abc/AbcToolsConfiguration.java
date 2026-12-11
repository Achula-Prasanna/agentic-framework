package io.github.achulaprasanna.agentic.abc;

import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway;
import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway;
import io.github.achulaprasanna.agentic.abc.mock.MockAbcGateway;
import io.github.achulaprasanna.agentic.abc.tools.AbcActionPreconditions;
import io.github.achulaprasanna.agentic.abc.tools.ProjectTools;
import io.github.achulaprasanna.agentic.abc.tools.ResourceTools;
import io.github.achulaprasanna.agentic.abc.tools.TimeTools;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The abc_ read tools on the mock gateway (Phase 2). A host imports this next to {@code @EnableAgenticFramework};
 * the framework's {@code BeanToolSource} finds the tools, and agents select them by their tags.
 *
 * <p>Tool beans are declared with their concrete types, which {@code BeanToolSource} needs to find them.
 * Phase 3 replaces the mock per module with the real gateway, selectable by configuration.
 */
@Configuration(proxyBeanMethods = false)
public class AbcToolsConfiguration {

    @Bean
    public MockAbcGateway mockAbcGateway() {
        return new MockAbcGateway(Clock.systemDefaultZone());
    }

    @Bean
    public ProjectTools abcProjectTools(ProjectGateway projectGateway) {
        return new ProjectTools(projectGateway);
    }

    @Bean
    public TimeTools abcTimeTools(TimeGateway timeGateway) {
        return new TimeTools(timeGateway);
    }

    @Bean
    public ResourceTools abcResourceTools(ResourceGateway resourceGateway) {
        return new ResourceTools(resourceGateway);
    }

    /** Confirmation-card text, entities and stale-data checks for the ABC tools that change data. */
    @Bean
    public AbcActionPreconditions abcActionPreconditions(TimeGateway timeGateway, ProjectGateway projectGateway) {
        return new AbcActionPreconditions(timeGateway, projectGateway);
    }
}
