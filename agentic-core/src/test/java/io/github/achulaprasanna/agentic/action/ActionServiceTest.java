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
        PendingAction open = actions.openChanges("c1").get(0);
        return actions.confirm(List.of(open.id()), pat).get(0);
    }

    private PendingAction run(String actionId) {
        return actions.executeConfirmed(List.of(actionId), TestUsers.request("c1"), ActionService.WriteGuard.DIRECT)
                .get(0);
    }

    private void propose(String arguments) {
        actions.propose("agent", add, arguments, as(TestUsers.request("c1")));
    }

    private List<String> ids(List<PendingAction> list) {
        return list.stream().map(PendingAction::id).toList();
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

        PendingAction done = run(confirmed.id());

        assertThat(done.status()).isEqualTo(ActionStatus.EXECUTED);
        assertThat(done.outcome()).isEqualTo("{\"added\":5}");
        assertThat(ledger.writes).containsExactly("pat:5");
        // a second execute (a retry, a duplicate message) never writes again
        assertThatThrownBy(() -> run(confirmed.id()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.calls).hasValue(1);
    }

    @Test
    void aFailedWriteIsRecordedAndNeverRetried() {
        ledger.fail = true;
        PendingAction confirmed = proposeAndConfirm("{\"amount\": 5}");

        PendingAction done = run(confirmed.id());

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
        assertThat(actions.openChanges("c1")).singleElement().extracting(PendingAction::arguments)
                .isEqualTo("{\"amount\": 7}");
    }

    // ---- change sets ----

    @Test
    void theChangesOfOneTurnFormOneSetAndANewTurnsFirstProposalSupersedesIt() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        List<PendingAction> first = actions.openChanges("c1");

        assertThat(first).extracting(PendingAction::position).containsExactly(1, 2);
        assertThat(first).extracting(PendingAction::changeSetId).containsOnly(first.get(0).changeSetId());
        assertThat(first).extracting(PendingAction::expiresAt).containsOnly(first.get(0).expiresAt());

        actions.newChangeSet("c1"); // the next turn
        propose("{\"amount\": 3}");

        assertThat(actions.openChanges("c1")).singleElement().satisfies(a -> {
            assertThat(a.position()).isEqualTo(1);
            assertThat(a.changeSetId()).isNotEqualTo(first.get(0).changeSetId());
        });
        assertThat(ids(first)).allSatisfy(id -> assertThat(actions.find(id)).get()
                .extracting(PendingAction::status).isEqualTo(ActionStatus.SUPERSEDED));
    }

    @Test
    void aRefusedFirstProposalLeavesTheOpenSetAlone() {
        propose("{\"amount\": 1}");
        actions.newChangeSet("c1");

        assertThatThrownBy(() -> propose("{\"wrong\": 1}")).isInstanceOf(ToolFailure.class);

        assertThat(actions.openChanges("c1")).extracting(PendingAction::arguments).containsExactly("{\"amount\": 1}");
    }

    @Test
    void theSameChangeProposedTwiceInATurnIsRecordedOnce() {
        var first = actions.propose("agent", add, "{\"amount\": 5, \"note\": \"x\"}", as(TestUsers.request("c1")));
        var again = actions.propose("agent", add, "{\"note\": \"x\", \"amount\": 5}", as(TestUsers.request("c1")));

        assertThat(first.recorded()).isTrue();
        assertThat(again.recorded()).isFalse();
        assertThat(again.resultText()).contains("already proposed", actions.openChanges("c1").get(0).id());
        assertThat(actions.openChanges("c1")).hasSize(1);
    }

    @Test
    void aChangeSetHoldsAtMostTheConfiguredNumberOfChanges() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("ledger", new Ledger());
        ToolCatalog own = new ToolCatalog(List.of(new BeanToolSource(beans)));
        CatalogTool ownAdd = own.tools().iterator().next();
        ActionService small = new ActionService(own, new InMemoryPendingActionStore(), audit, List::of, List::of,
                Clock.systemUTC(), new ActionSettings(ActionSettings.DEFAULTS.ttl(), 10, 2));
        small.propose("agent", ownAdd, "{\"amount\": 1}", as(TestUsers.request("c1")));
        small.propose("agent", ownAdd, "{\"amount\": 2}", as(TestUsers.request("c1")));

        assertThatThrownBy(() -> small.propose("agent", ownAdd, "{\"amount\": 3}", as(TestUsers.request("c1"))))
                .isInstanceOfSatisfying(ToolFailure.class, e -> {
                    assertThat(e.code()).isEqualTo("too_many_changes");
                    assertThat(e.getMessage()).contains("At most 2 changes", "gaps");
                });
        assertThat(small.openChanges("c1")).hasSize(2);
    }

    @Test
    void confirmingSomeChangesCancelsTheOnesLeftOut() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        propose("{\"amount\": 3}");
        List<PendingAction> open = actions.openChanges("c1");

        List<PendingAction> decided = actions.confirm(List.of(open.get(0).id(), open.get(2).id()),
                TestUsers.request("c1"));

        assertThat(decided).extracting(PendingAction::position, PendingAction::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(1, ActionStatus.CONFIRMED),
                org.assertj.core.groups.Tuple.tuple(2, ActionStatus.CANCELLED),
                org.assertj.core.groups.Tuple.tuple(3, ActionStatus.CONFIRMED));
        assertThat(decided.get(1).outcome()).contains("left out");
        assertThat(actions.openChanges("c1")).isEmpty();
    }

    @Test
    void cancellingOneChangeCancelsItsWholeSet() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        List<PendingAction> open = actions.openChanges("c1");

        List<PendingAction> cancelled = actions.cancel(open.get(1).id(), TestUsers.request("c1"));

        assertThat(cancelled).extracting(PendingAction::status).containsOnly(ActionStatus.CANCELLED);
        assertThat(cancelled).hasSize(2);
        assertThat(ledger.calls).hasValue(0);
    }

    @Test
    void aDecisionIsAllOrNothing() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        List<PendingAction> open = actions.openChanges("c1");
        RequestContext pat = TestUsers.request("c1");
        actions.confirm(List.of(open.get(0).id(), open.get(1).id()), pat);

        // a second click: nothing more is recorded
        assertThatThrownBy(() -> actions.confirm(List.of(open.get(0).id(), open.get(1).id()), pat))
                .isInstanceOfSatisfying(ActionNotOpenException.class,
                        e -> assertThat(e.reason()).isEqualTo(ActionNotOpenException.Reason.ALREADY_DECIDED));
        assertThat(audit.trail(open.get(0).id())).extracting(AuditEvent::type)
                .containsExactly(ActionStatus.PROPOSED, ActionStatus.CONFIRMED);

        // an id from another set (superseded) in the same decision: refused, the open set untouched
        actions.newChangeSet("c1");
        propose("{\"amount\": 3}");
        String fresh = actions.openChanges("c1").get(0).id();
        assertThatThrownBy(() -> actions.confirm(List.of(fresh, open.get(0).id()), pat))
                .isInstanceOf(ActionNotOpenException.class);
        assertThat(actions.find(fresh)).get().extracting(PendingAction::status).isEqualTo(ActionStatus.PROPOSED);
        assertThatThrownBy(() -> actions.confirm(List.of(), pat)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSkippedChangeIsFinalAndAudited() {
        PendingAction confirmed = proposeAndConfirm("{\"amount\": 5}");

        PendingAction skipped = actions.skip(confirmed.id(), "not run, because change 1 of the same set failed");

        assertThat(skipped.status()).isEqualTo(ActionStatus.SKIPPED);
        assertThat(skipped.status().isFinal()).isTrue();
        assertThat(actions.skip(confirmed.id(), "again").status()).isEqualTo(ActionStatus.SKIPPED);
        assertThat(audit.trail(confirmed.id())).extracting(AuditEvent::type)
                .containsExactly(ActionStatus.PROPOSED, ActionStatus.CONFIRMED, ActionStatus.SKIPPED);
        assertThatThrownBy(() -> run(confirmed.id()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger.calls).hasValue(0);
    }

    @Test
    void aConfirmedSetRunsInOrderAndStopsAtTheFirstChangeNotCarriedOut() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        propose("{\"amount\": 3}");
        RequestContext pat = TestUsers.request("c1");
        List<String> all = ids(actions.openChanges("c1"));
        actions.confirm(all, pat);
        AtomicInteger writes = new AtomicInteger();

        List<PendingAction> done = actions.executeConfirmed(all, pat, write -> {
            if (writes.incrementAndGet() == 2) {
                ledger.fail = true; // the second write fails
            }
            return write.get();
        });

        assertThat(done).extracting(PendingAction::status).containsExactly(
                ActionStatus.EXECUTED, ActionStatus.FAILED, ActionStatus.SKIPPED);
        assertThat(done.get(2).outcome()).contains("change 2 of the same set was not carried out");
        assertThat(ledger.writes).containsExactly("pat:1");
        assertThat(writes).as("the skipped change never reached the guard").hasValue(2);
    }

    @Test
    void aCancelBetweenTwoWritesLeavesTheRestConfirmedForTheCallerToReopen() {
        propose("{\"amount\": 1}");
        propose("{\"amount\": 2}");
        RequestContext pat = TestUsers.request("c1");
        List<String> all = ids(actions.openChanges("c1"));
        actions.confirm(all, pat);

        // the guard finishes the first write, then reports the turn's cancel
        assertThatThrownBy(() -> actions.executeConfirmed(all, pat, write -> {
            write.get();
            throw new IllegalStateException("cancelled after the write");
        })).hasMessageContaining("cancelled");

        assertThat(actions.find(all.get(0))).get().extracting(PendingAction::status).isEqualTo(ActionStatus.EXECUTED);
        assertThat(actions.find(all.get(1))).get().extracting(PendingAction::status).isEqualTo(ActionStatus.CONFIRMED);
        all.forEach(actions::reopen);
        assertThat(actions.openChanges("c1")).extracting(PendingAction::id).containsExactly(all.get(1));
        assertThat(ledger.writes).containsExactly("pat:1");
    }
}
