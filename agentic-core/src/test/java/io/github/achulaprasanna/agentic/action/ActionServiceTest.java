package io.github.achulaprasanna.agentic.action;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderRequest;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.support.TestUsers;
import io.github.achulaprasanna.agentic.tool.AgentToolProvider;
import io.github.achulaprasanna.agentic.tool.BeanToolSource;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import io.github.achulaprasanna.agentic.tool.ToolRuntime;
import io.github.achulaprasanna.agentic.tool.ToolSettings;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** The action life cycle without agents: arguments, execution as the confirming user, failures, the proposing path. */
class ActionServiceTest {

    /** A write tool that records who ran it and can be told to fail. */
    public static class Ledger {
        final List<String> writes = new CopyOnWriteArrayList<>();
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean fail;

        @Tool(name = "ledger_add", value = "Adds an amount to the ledger.", metadata = """
                {"domainHint": "ledger", "readOnlyHint": false}""")
        public String add(@P("the amount") Integer amount, @P(value = "a note", required = false) String note,
                AgenticScope scope) {
            calls.incrementAndGet();
            if (fail) {
                throw new ToolFailure("invalid_state", "the ledger is closed");
            }
            writes.add(RequestContext.from(scope).user().userId() + ":" + amount);
            return "{\"added\":" + amount + "}";
        }
    }

    private final Ledger ledger = new Ledger();
    private final ToolCatalog catalog;
    private final InMemoryAuditStore audit = new InMemoryAuditStore();
    private final ActionService actions;
    private final CatalogTool add;

    ActionServiceTest() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("ledger", ledger);
        catalog = new ToolCatalog(List.of(new BeanToolSource(beans)));
        actions = new ActionService(catalog, new InMemoryPendingActionStore(), audit, List::of, List::of,
                Clock.systemUTC(), ActionSettings.DEFAULTS);
        add = catalog.tools().iterator().next();
    }

    private static InvocationContext as(RequestContext caller) {
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, caller);
        return InvocationContext.builder().managedParameters(Map.of(AgenticScope.class, scope)).build();
    }

    private PendingAction proposeAndConfirm(String arguments) {
        RequestContext pat = TestUsers.request("c1");
        actions.propose("agent", add, arguments, as(pat));
        PendingAction open = actions.open("c1").orElseThrow();
        return actions.decide(open.id(), pat, ActionService.Decision.CONFIRM);
    }

    @Test
    void argumentsAreCheckedAgainstTheToolsSchemaBeforeAnythingIsStored() {
        RequestContext pat = TestUsers.request("c1");

        for (String bad : List.of("not json", "[1]", "{\"note\":\"x\"}", "{\"amount\":1,\"other\":2}")) {
            assertThatThrownBy(() -> actions.propose("agent", add, bad, as(pat)))
                    .as(bad).isInstanceOfSatisfying(ToolFailure.class,
                            e -> assertThat(e.code()).isEqualTo("invalid_arguments"));
        }
        assertThat(actions.recent("c1", 10)).isEmpty();
        assertThat(ledger.calls).hasValue(0);
    }

    @Test
    void theConfirmedWriteRunsOnceAsTheConfirmingUser() {
        PendingAction confirmed = proposeAndConfirm("{\"amount\": 5}");

        PendingAction done = actions.execute(confirmed.id(), TestUsers.request("c1"));

        assertThat(done.status()).isEqualTo(ActionStatus.EXECUTED);
        assertThat(done.outcome()).isEqualTo("{\"added\":5}");
        assertThat(ledger.writes).containsExactly("pat:5");
        // a second execute (a retry, a duplicate message) never writes again
        assertThatThrownBy(() -> actions.execute(confirmed.id(), TestUsers.request("c1")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.calls).hasValue(1);
    }

    @Test
    void aFailedWriteIsRecordedAndNeverRetried() {
        ledger.fail = true;
        PendingAction confirmed = proposeAndConfirm("{\"amount\": 5}");

        PendingAction done = actions.execute(confirmed.id(), TestUsers.request("c1"));

        assertThat(done.status()).isEqualTo(ActionStatus.FAILED);
        assertThat(done.outcome()).contains("the ledger is closed");
        assertThat(ledger.calls).hasValue(1);
        assertThat(audit.trail(confirmed.id())).extracting(AuditEvent::type).containsExactly(
                ActionStatus.PROPOSED, ActionStatus.CONFIRMED, ActionStatus.EXECUTING, ActionStatus.FAILED);
    }

    @Test
    void anAgentsCallOfAWriteToolOnlyProposes() throws Exception {
        ToolRuntime runtime = new ToolRuntime(catalog, new ToolSettings(2000, 5),
                new OpenAiTokenCountEstimator("gpt-4o"), List::of, actions);
        var provided = new AgentToolProvider("agent", runtime, Set.of("ledger"), 5)
                .provideTools(new ToolProviderRequest("m1", UserMessage.from("hi")));
        ToolSpecification spec = provided.tools().keySet().iterator().next();
        ToolExecutor executor = provided.tools().get(spec);

        String result = executor.executeWithContext(ToolExecutionRequest.builder().id("1").name("ledger_add")
                .arguments("{\"amount\": 7}").build(), as(TestUsers.request("c1"))).resultText();

        assertThat(result).contains("\"status\":\"awaiting_confirmation\"", "\"executed\":false");
        assertThat(ledger.calls).hasValue(0);
        assertThat(actions.open("c1")).get().extracting(PendingAction::arguments).isEqualTo("{\"amount\": 7}");
    }
}
