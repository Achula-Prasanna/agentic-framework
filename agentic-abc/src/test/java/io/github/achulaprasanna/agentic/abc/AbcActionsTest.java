package io.github.achulaprasanna.agentic.abc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.github.achulaprasanna.agentic.AgenticAssistant;
import io.github.achulaprasanna.agentic.AssistantReply;
import io.github.achulaprasanna.agentic.abc.mock.MockAbcGateway;
import io.github.achulaprasanna.agentic.action.ActionNotOpenException;
import io.github.achulaprasanna.agentic.action.ActionService;
import io.github.achulaprasanna.agentic.action.ActionStatus;
import io.github.achulaprasanna.agentic.action.AuditEvent;
import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.spring.EnableAgenticFramework;
import io.github.achulaprasanna.agentic.support.ScriptedChatModel;
import io.github.achulaprasanna.agentic.support.ScriptedModelProvider;
import io.github.achulaprasanna.agentic.tool.ToolAccessPolicy;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;

/**
 * Phase 5 end to end, with real LangChain4j agents (scripted model) and the mock gateway: propose → confirm →
 * execute, cancel, double confirm, stale data, permissions at proposal and execution, expiry, supersession, and change
 * sets (several changes in one turn, decided together, run in order).
 */
class AbcActionsTest {

    /** A host policy: when set, nobody may use tools that change data. */
    static final AtomicBoolean DENY_WRITES = new AtomicBoolean();

    @Configuration
    @EnableAgenticFramework
    @Import(AbcToolsConfiguration.class)
    static class Config {
        @Bean
        ScriptedModelProvider scriptedModelProvider() {
            return new ScriptedModelProvider();
        }

        @Bean
        ToolAccessPolicy writesPolicy() {
            return (agent, tools, caller) -> DENY_WRITES.get()
                    ? tools.stream().filter(t -> !t.changesData()).toList()
                    : tools;
        }
    }

    static final RequestContext DEMO = RequestContext.of("c1",
            new UserContext("demo.user", "Demo User", Locale.US, ZoneId.of("UTC")));
    static final String ADD_6H = """
            {"timesheetId": "50002", "projectId": "30123", "taskName": "Design", "hours": 6}""";

    private AnnotationConfigApplicationContext ctx;
    private AgenticAssistant assistant;

    private void start(Map<String, Object> overrides) {
        Map<String, Object> props = new HashMap<>(Map.of(
                "agentic.definitions.location", "classpath:/abc-test-agents/",
                "agentic.prompts.location", "classpath:/test-prompts/",
                "agentic.models.location", "classpath:/test-models.yaml",
                "agentic.limits.timeout", "10s"));
        props.putAll(overrides);
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", props));
        ctx.register(Config.class);
        ctx.refresh();
        assistant = ctx.getBean(AgenticAssistant.class);
    }

    @AfterEach
    void stop() {
        DENY_WRITES.set(false);
        if (ctx != null) {
            ctx.close();
        }
    }

    private ScriptedChatModel model(String profile) {
        return ctx.getBean(ScriptedModelProvider.class).model(profile);
    }

    private MockAbcGateway gateway() {
        return ctx.getBean(MockAbcGateway.class);
    }

    private int lines(String timesheetId) {
        return gateway().getTimesheet(DEMO.user(), timesheetId).orElseThrow().lines().size();
    }

    /** "Log 6 hours on the Apollo design task": the time agent proposes, the supervisor asks to confirm. */
    private AssistantReply propose(RequestContext who) {
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "add 6 h for Design on Apollo to 50002"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Please confirm: add 6 h for Design on Apollo."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_6H),
                ScriptedChatModel.envelope("needs_confirmation", "Proposed: add 6 h. Please confirm."));
        return assistant.chat(who, "Log 6 hours on the Apollo design task");
    }

    private AssistantReply decided(String answer, java.util.function.Supplier<io.github.achulaprasanna.agentic.execution.TurnHandle> decision)
            throws Exception {
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "%s"}}""".formatted(answer));
        return decision.get().result().get(10, TimeUnit.SECONDS);
    }

    private void awaitFree() {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (assistant.activeTurn("c1").isPresent()) {
            assertThat(System.nanoTime()).as("conversation still busy").isLessThan(until);
            Thread.onSpinWait();
        }
    }

    private List<ActionStatus> trail(String actionId) {
        return ctx.getBean(ActionService.class).trail(actionId).stream().map(AuditEvent::type).toList();
    }

    @Test
    void aProposalChangesNothingAndConfirmingAppliesItOnceWithAFullAuditTrail() throws Exception {
        start(Map.of());
        int before = lines("50002");

        AssistantReply proposal = propose(DEMO);

        PendingAction action = proposal.proposedActions().get(0);
        assertThat(action.status()).isEqualTo(ActionStatus.PROPOSED);
        assertThat(action.summary())
                .startsWith("Add 6 h for 'Design' on Apollo (30123) to time sheet 50002 (week of ");
        assertThat(action.entities()).extracting(e -> e.type() + ":" + e.id())
                .containsExactly("timesheet:50002", "project:30123");
        assertThat(lines("50002")).as("nothing written by the proposal").isEqualTo(before);
        // the model was told it awaits confirmation, never that it ran
        assertThat(toolResults(last(model("fast").requests()))).singleElement().asString()
                .contains("\"status\":\"awaiting_confirmation\"", "\"executed\":false", action.id());

        AssistantReply confirmed = decided("Done: 6 h added to time sheet 50002.",
                () -> assistant.confirmAction(DEMO, action.id(), null));

        assertThat(confirmed.answer()).isEqualTo("Done: 6 h added to time sheet 50002.");
        assertThat(lines("50002")).isEqualTo(before + 1);
        assertThat(assistant.actions("c1").get(0).status()).isEqualTo(ActionStatus.EXECUTED);
        assertThat(trail(action.id())).containsExactly(ActionStatus.PROPOSED, ActionStatus.CONFIRMED,
                ActionStatus.EXECUTING, ActionStatus.EXECUTED);
        // the supervisor got the outcome as data, from the action-outcome prompt
        assertThat(userText(last(model("default").requests())))
                .contains("The user's decision: confirmed", "result: EXECUTED");
    }

    @Test
    void cancellingWritesNothingAndTheAssistantAcknowledges() throws Exception {
        start(Map.of());
        int before = lines("50002");
        PendingAction action = propose(DEMO).proposedActions().get(0);

        AssistantReply reply = decided("OK, nothing was changed.",
                () -> assistant.cancelAction(DEMO, action.id(), null));

        assertThat(reply.answer()).isEqualTo("OK, nothing was changed.");
        assertThat(lines("50002")).isEqualTo(before);
        assertThat(trail(action.id())).containsExactly(ActionStatus.PROPOSED, ActionStatus.CANCELLED);
        assertThat(userText(last(model("default").requests()))).contains("result: CANCELLED");
    }

    @Test
    void confirmingTwiceWritesOnce() throws Exception {
        start(Map.of());
        int before = lines("50002");
        PendingAction action = propose(DEMO).proposedActions().get(0);
        decided("Done.", () -> assistant.confirmAction(DEMO, action.id(), null));

        assertThatThrownBy(() -> assistant.confirmAction(DEMO, action.id(), null))
                .isInstanceOfSatisfying(ActionNotOpenException.class, e -> {
                    assertThat(e.reason()).isEqualTo(ActionNotOpenException.Reason.ALREADY_DECIDED);
                    assertThat(e.status()).isEqualTo(ActionStatus.EXECUTED);
                });
        assertThat(lines("50002")).isEqualTo(before + 1);
    }

    @Test
    void dataChangedAfterTheProposalMeansNoWrite() throws Exception {
        start(Map.of());
        PendingAction action = propose(DEMO).proposedActions().get(0);
        gateway().addTimesheetLine(DEMO.user(), "50002", "30123", "Elsewhere", 1); // changed meanwhile
        int before = lines("50002");

        decided("The time sheet changed; shall I propose it again?",
                () -> assistant.confirmAction(DEMO, action.id(), null));

        PendingAction stale = assistant.actions("c1").get(0);
        assertThat(stale.status()).isEqualTo(ActionStatus.STALE);
        assertThat(stale.outcome()).contains("the data changed since the change was proposed");
        assertThat(lines("50002")).isEqualTo(before);
        assertThat(userText(last(model("default").requests()))).contains("result: STALE");
    }

    @Test
    void permissionIsCheckedWhenProposingAndAgainWhenExecuting() throws Exception {
        start(Map.of());
        // at proposal: the policy hides write tools, so the model cannot even propose
        DENY_WRITES.set(true);
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "add 6 h"}}""", """
                {"agentName": "done", "arguments": {"response": "You can't change that time sheet."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_6H),
                ScriptedChatModel.envelope("error", "No permission."));
        AssistantReply refused = assistant.chat(DEMO, "Log 6 hours");
        assertThat(refused.proposedActions()).isEmpty();
        assertThat(model("fast").requests().get(0).toolSpecifications()).extracting(ToolSpecification::name)
                .doesNotContain("abc_add_timesheet_line");
        assertThat(toolResults(last(model("fast").requests()))).singleElement().asString()
                .contains("\"code\":\"unknown_tool\"");

        // at execution: allowed when proposed, revoked before the click
        DENY_WRITES.set(false);
        int before = lines("50002");
        PendingAction action = propose(DEMO).proposedActions().get(0);
        DENY_WRITES.set(true);
        decided("You no longer have permission.", () -> assistant.confirmAction(DEMO, action.id(), null));

        assertThat(assistant.actions("c1").get(0).status()).isEqualTo(ActionStatus.DENIED);
        assertThat(lines("50002")).isEqualTo(before);
    }

    @Test
    void theHostsOwnRulesRefuseAtProposal() {
        start(Map.of());
        RequestContext pat = RequestContext.of("c2",
                new UserContext("pat", "Pat Example", Locale.US, ZoneId.of("UTC")));

        AssistantReply reply = propose(pat); // 50002 is Demo User's time sheet, not Pat's

        assertThat(reply.proposedActions()).isEmpty();
        assertThat(toolResults(last(model("fast").requests()))).singleElement().asString()
                .contains("\"code\":\"not_allowed\"", "is not yours");
    }

    @Test
    void onlyTheProposingUserCanDecideAndOnlyBeforeExpiry() throws Exception {
        start(Map.of("agentic.actions.ttl", "300ms"));
        PendingAction action = propose(DEMO).proposedActions().get(0);
        RequestContext other = RequestContext.of("c1",
                new UserContext("kim", "Kim", Locale.US, ZoneId.of("UTC")));

        assertThatThrownBy(() -> assistant.confirmAction(other, action.id(), null))
                .isInstanceOfSatisfying(ActionNotOpenException.class,
                        e -> assertThat(e.reason()).isEqualTo(ActionNotOpenException.Reason.NOT_YOURS));

        Thread.sleep(400);
        assertThatThrownBy(() -> assistant.confirmAction(DEMO, action.id(), null))
                .isInstanceOfSatisfying(ActionNotOpenException.class,
                        e -> assertThat(e.reason()).isEqualTo(ActionNotOpenException.Reason.EXPIRED));
        assertThat(trail(action.id())).containsExactly(ActionStatus.PROPOSED, ActionStatus.EXPIRED);
    }

    @Test
    void aNewProposalSupersedesTheOpenOneAndTheChatIsNeverBlocked() throws Exception {
        start(Map.of());
        PendingAction first = propose(DEMO).proposedActions().get(0);

        // something else entirely: answered normally while the proposal waits
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "Apollo is RED."}}""");
        assertThat(assistant.chat(DEMO, "How is Apollo?").answer()).isEqualTo("Apollo is RED.");
        assertThat(systemText(last(model("default").requests())))
                .contains("action " + first.id() + ": Add 6 h", "waiting for the user's confirmation until");

        PendingAction second = propose(DEMO).proposedActions().get(0);

        assertThat(assistant.actions("c1")).extracting(PendingAction::id, PendingAction::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(second.id(), ActionStatus.PROPOSED),
                org.assertj.core.groups.Tuple.tuple(first.id(), ActionStatus.SUPERSEDED));
        assertThatThrownBy(() -> assistant.confirmAction(DEMO, first.id(), null))
                .isInstanceOf(ActionNotOpenException.class);
    }

    private static List<String> toolResults(ChatRequest request) {
        return request.messages().stream().filter(ToolExecutionResultMessage.class::isInstance)
                .map(m -> ((ToolExecutionResultMessage) m).text()).toList();
    }

    private static String userText(ChatRequest request) {
        return request.messages().stream().filter(UserMessage.class::isInstance)
                .map(m -> ((UserMessage) m).singleText()).reduce((a, b) -> b).orElse("");
    }

    private static String systemText(ChatRequest request) {
        return request.messages().stream().filter(SystemMessage.class::isInstance)
                .map(m -> ((SystemMessage) m).text()).findFirst().orElse("");
    }

    private static <T> T last(List<T> list) {
        return list.get(list.size() - 1);
    }

    // ---- hardening: the confirmation flow under failures ----

    @Test
    void theModelFailingAfterTheWriteStillLeavesTheOutcomeOnRecord() throws Exception {
        start(Map.of());
        int before = lines("50002");
        PendingAction action = propose(DEMO).proposedActions().get(0);
        model("default").plan(ScriptedChatModel.failure("http"));

        assertThatThrownBy(() -> assistant.confirmAction(DEMO, action.id(), null).result().get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(io.github.achulaprasanna.agentic.execution.TurnFailedException.class);

        // written once, and the outcome is on record for the UI and for the supervisor's next turn
        assertThat(lines("50002")).isEqualTo(before + 1);
        assertThat(assistant.actions("c1").get(0).status()).isEqualTo(ActionStatus.EXECUTED);
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "Yes, the 6 hours were added."}}""");
        assistant.chat(DEMO, "Did it go through?");
        assertThat(systemText(last(model("default").requests()))).contains("action " + action.id(), "done");
    }

    @Test
    void aFailureWhileCheckingTheDataNeverLeavesTheActionExecuting() throws Exception {
        start(Map.of());
        PendingAction action = propose(DEMO).proposedActions().get(0);
        gateway().forgetTimesheet("50002"); // the stale check's own read now fails

        decided("That didn't work.", () -> assistant.confirmAction(DEMO, action.id(), null));

        PendingAction failed = assistant.actions("c1").get(0);
        assertThat(failed.status()).isEqualTo(ActionStatus.FAILED);
        assertThat(failed.outcome()).contains("No time sheet with id '50002'");
        assertThat(trail(action.id())).endsWith(ActionStatus.CONFIRMED, ActionStatus.FAILED);
    }

    @Test
    void aConfirmationIsNeverLeftHangingWhateverHappensToItsTurn() throws Exception {
        start(Map.of());
        ActionService service = ctx.getBean(ActionService.class);
        for (int i = 0; i < 30; i++) {
            List<String> ids = ids(proposeSet(ADD_6H_CALL, ADD_2H_CALL).proposedActions());
            model("default").plan("""
                    {"agentName": "done", "arguments": {"response": "ok"}}""");
            var turn = assistant.confirmActions(DEMO, ids, null);
            turn.cancel(); // races the writes: before them, between them, during one, or after them
            try {
                turn.result().get(10, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException expected) {
                // cancelled
            }
            // the turn's result is complete: every change is final or open again, never in between, and a change
            // never ran after one that didn't
            List<ActionStatus> after = ids.stream()
                    .map(id -> service.find(id).orElseThrow().status()).toList();
            assertThat(after).as("round %d", i).isIn(
                    List.of(ActionStatus.EXECUTED, ActionStatus.EXECUTED),
                    List.of(ActionStatus.EXECUTED, ActionStatus.PROPOSED),
                    List.of(ActionStatus.PROPOSED, ActionStatus.PROPOSED));
            awaitFree();
            if (after.contains(ActionStatus.PROPOSED)) {
                String open = ids.get(after.indexOf(ActionStatus.PROPOSED));
                decided("ok", () -> assistant.cancelAction(DEMO, open, null));
                awaitFree();
            }
        }
    }

    @Test
    void theProposalsFromATurnThatDidNotCompleteAreWithdrawnAndCannotBeConfirmed() {
        start(Map.of());
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "add 6 h and 2 h"}}""",
                ScriptedChatModel.failure("http")); // the supervisor fails after the proposals
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_6H),
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_2H),
                ScriptedChatModel.envelope("needs_confirmation", "Proposed: add 6 h and 2 h."));

        assertThatThrownBy(() -> assistant.chat(DEMO, "Log 6 and 2 hours"))
                .isInstanceOf(io.github.achulaprasanna.agentic.execution.TurnFailedException.class);

        assertThat(assistant.actions("c1")).hasSize(2)
                .extracting(PendingAction::status).containsOnly(ActionStatus.WITHDRAWN);
        assertThatThrownBy(() -> assistant.confirmAction(DEMO, assistant.actions("c1").get(0).id(), null))
                .isInstanceOfSatisfying(ActionNotOpenException.class,
                        e -> assertThat(e.reason()).isEqualTo(ActionNotOpenException.Reason.ALREADY_DECIDED));
    }

    // ---- change sets: several changes in one request ----

    static final String ADD_2H = """
            {"timesheetId": "50002", "projectId": "30123", "taskName": "Testing", "hours": 2}""";
    static final String SUBMIT = """
            {"timesheetId": "50002"}""";
    static final String[] ADD_6H_CALL = {"abc_add_timesheet_line", ADD_6H};
    static final String[] ADD_2H_CALL = {"abc_add_timesheet_line", ADD_2H};
    static final String[] SUBMIT_CALL = {"abc_submit_timesheet", SUBMIT};

    /** One request, one brief: the time agent proposes the given changes in this order. */
    private AssistantReply proposeSet(String[]... calls) {
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "make these changes to 50002"}}""",
                """
                {"agentName": "done", "arguments": {"response": "Please confirm the changes."}}""");
        List<dev.langchain4j.data.message.AiMessage> replies = new java.util.ArrayList<>();
        for (String[] call : calls) {
            replies.add(ScriptedChatModel.toolCall(call[0], call[1]));
        }
        replies.add(ScriptedChatModel.envelope("needs_confirmation", "Proposed " + calls.length + " changes."));
        model("fast").specialist(replies.toArray(dev.langchain4j.data.message.AiMessage[]::new));
        return assistant.chat(DEMO, "Log 6 h on Design and 2 h on Testing, then submit my time sheet");
    }

    private static List<String> ids(List<PendingAction> actions) {
        return actions.stream().map(PendingAction::id).toList();
    }

    private String status(String timesheetId) {
        return gateway().getTimesheet(DEMO.user(), timesheetId).orElseThrow().status();
    }

    @Test
    void theChangesOfOneRequestAreOneSetConfirmedTogetherAndRunInOrder() throws Exception {
        start(Map.of());
        int before = lines("50002");

        AssistantReply proposal = proposeSet(ADD_6H_CALL, ADD_2H_CALL, SUBMIT_CALL);

        List<PendingAction> set = proposal.proposedActions();
        assertThat(set).extracting(PendingAction::position).containsExactly(1, 2, 3);
        assertThat(set).extracting(PendingAction::changeSetId).containsOnly(set.get(0).changeSetId());
        assertThat(set).extracting(PendingAction::status).containsOnly(ActionStatus.PROPOSED);
        assertThat(lines("50002")).as("nothing written by the proposals").isEqualTo(before);

        AssistantReply confirmed = decided("All three changes were made.",
                () -> assistant.confirmActions(DEMO, ids(set), null));

        // in order, and the set's own writes did not make its later changes look stale
        assertThat(lines("50002")).isEqualTo(before + 2);
        assertThat(status("50002")).isEqualTo("SUBMITTED");
        assertThat(assistant.actions("c1")).extracting(PendingAction::status).containsOnly(ActionStatus.EXECUTED);
        assertThat(confirmed.answer()).isEqualTo("All three changes were made.");
        // one confirmation turn, one outcome message listing every change
        assertThat(userText(last(model("default").requests())))
                .contains("The user's decision: confirmed", "1. Add 6 h", "2. Add 2 h", "3. ")
                .containsPattern("(?s)result: EXECUTED.*result: EXECUTED.*result: EXECUTED");
    }

    @Test
    void dataChangedByAnotherBeforeTheConfirmationRunsNothingOfTheSet() throws Exception {
        start(Map.of());
        List<PendingAction> set = proposeSet(ADD_6H_CALL, ADD_2H_CALL, SUBMIT_CALL).proposedActions();
        gateway().addTimesheetLine(DEMO.user(), "50002", "30123", "Elsewhere", 1); // someone else, meanwhile
        int before = lines("50002");

        decided("The time sheet changed meanwhile; nothing was changed.",
                () -> assistant.confirmActions(DEMO, ids(set), null));

        assertThat(lines("50002")).isEqualTo(before);
        assertThat(status("50002")).isEqualTo("DRAFT");
        assertThat(ids(set)).extracting(id -> ctx.getBean(ActionService.class).find(id).orElseThrow().status())
                .containsExactly(ActionStatus.STALE, ActionStatus.SKIPPED, ActionStatus.SKIPPED);
        assertThat(userText(last(model("default").requests())))
                .contains("result: STALE", "result: SKIPPED", "change 1 of the same set was not carried out");
    }

    @Test
    void aChangeThatFailsStopsTheChangesAfterIt() throws Exception {
        start(Map.of());
        // submitted first, so adding hours to it afterwards fails
        List<PendingAction> set = proposeSet(SUBMIT_CALL, ADD_6H_CALL, ADD_2H_CALL).proposedActions();
        int before = lines("50002");

        decided("The time sheet was submitted; the hours were not added.",
                () -> assistant.confirmActions(DEMO, ids(set), null));

        assertThat(status("50002")).isEqualTo("SUBMITTED");
        assertThat(lines("50002")).isEqualTo(before);
        assertThat(ids(set)).extracting(id -> ctx.getBean(ActionService.class).find(id).orElseThrow().status())
                .containsExactly(ActionStatus.EXECUTED, ActionStatus.FAILED, ActionStatus.SKIPPED);
    }

    @Test
    void changesLeftOutOfTheConfirmationAreCancelledAndNeverRun() throws Exception {
        start(Map.of());
        List<PendingAction> set = proposeSet(ADD_6H_CALL, ADD_2H_CALL, SUBMIT_CALL).proposedActions();
        int before = lines("50002");

        decided("6 h added and the time sheet submitted; the 2 h were left out.",
                () -> assistant.confirmActions(DEMO, List.of(set.get(0).id(), set.get(2).id()), null));

        assertThat(lines("50002")).isEqualTo(before + 1);
        assertThat(status("50002")).isEqualTo("SUBMITTED");
        PendingAction leftOut = ctx.getBean(ActionService.class).find(set.get(1).id()).orElseThrow();
        assertThat(leftOut.status()).isEqualTo(ActionStatus.CANCELLED);
        assertThat(leftOut.outcome()).contains("left out");
        assertThat(userText(last(model("default").requests()))).contains("2. Add 2 h", "result: CANCELLED");
    }

    @Test
    void cancelOnTheCardCancelsTheWholeSet() throws Exception {
        start(Map.of());
        List<PendingAction> set = proposeSet(ADD_6H_CALL, ADD_2H_CALL).proposedActions();
        int before = lines("50002");

        decided("OK, nothing was changed.", () -> assistant.cancelAction(DEMO, set.get(0).id(), null));

        assertThat(assistant.actions("c1")).extracting(PendingAction::status).containsOnly(ActionStatus.CANCELLED);
        assertThat(lines("50002")).isEqualTo(before);
        assertThat(userText(last(model("default").requests())))
                .contains("The user's decision: cancelled", "1. Add 6 h", "2. Add 2 h");
        assertThatThrownBy(() -> assistant.confirmAction(DEMO, set.get(1).id(), null))
                .isInstanceOf(ActionNotOpenException.class);
    }

    @Test
    void theSameChangeProposedTwiceInATurnIsOneChange() {
        start(Map.of());

        AssistantReply reply = proposeSet(ADD_6H_CALL, ADD_6H_CALL);

        assertThat(reply.proposedActions()).hasSize(1);
        assertThat(toolResults(last(model("fast").requests()))).last().asString()
                .contains("already proposed", reply.proposedActions().get(0).id());
    }

    @Test
    void briefsInOneTurnShareOneSetAndTheNextTurnsProposalSupersedesIt() {
        start(Map.of());
        // the supervisor briefs the time agent twice in one turn, one change each time
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "add 6 h"}}""", """
                {"agentName": "timesheet-agent", "arguments": {"task": "add 2 h"}}""", """
                {"agentName": "done", "arguments": {"response": "Please confirm both."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_6H),
                ScriptedChatModel.envelope("needs_confirmation", "Proposed: add 6 h."),
                ScriptedChatModel.toolCall("abc_add_timesheet_line", ADD_2H),
                ScriptedChatModel.envelope("needs_confirmation", "Proposed: add 2 h."));

        List<PendingAction> first = assistant.chat(DEMO, "Log 6 h on Design and 2 h on Testing").proposedActions();

        assertThat(first).extracting(PendingAction::position).containsExactly(1, 2);
        assertThat(first).extracting(PendingAction::changeSetId).containsOnly(first.get(0).changeSetId());

        // the supervisor's context shows the open set as one group, in order
        model("default").plan("""
                {"agentName": "done", "arguments": {"response": "They are waiting for your confirmation."}}""");
        assistant.chat(DEMO, "What is waiting?");
        assertThat(systemText(last(model("default").requests())))
                .contains("Proposed together at", "1. action " + first.get(0).id() + ": Add 6 h",
                        "2. action " + first.get(1).id() + ": Add 2 h");

        List<PendingAction> next = proposeSet(SUBMIT_CALL).proposedActions();

        assertThat(next).singleElement().extracting(PendingAction::changeSetId)
                .isNotEqualTo(first.get(0).changeSetId());
        assertThat(ids(first)).extracting(id -> ctx.getBean(ActionService.class).find(id).orElseThrow().status())
                .containsOnly(ActionStatus.SUPERSEDED);
    }

    @Test
    void newChangesAreBoundedByTheSetSizeNotByTheLookupBudget() {
        start(Map.of("agentic.tools.max-calls", "1", "agentic.actions.max-changes", "2"));

        AssistantReply reply = proposeSet(ADD_6H_CALL, ADD_2H_CALL, SUBMIT_CALL);

        // two new changes despite a budget of one call; the third is over the set size and refused
        assertThat(reply.proposedActions()).extracting(PendingAction::toolName)
                .containsExactly("abc_add_timesheet_line", "abc_add_timesheet_line");
        assertThat(toolResults(last(model("fast").requests()))).last().asString()
                .contains("too_many_changes", "At most 2 changes");
    }

    @Test
    void afterAConfirmationTheSupervisorCanProposeTheRequestsNextStep() throws Exception {
        start(Map.of());
        PendingAction add = proposeSet(ADD_6H_CALL).proposedActions().get(0);
        // the confirmation turn: the outcome arrives, the supervisor briefs the time agent for the next step
        model("default").plan("""
                {"agentName": "timesheet-agent", "arguments": {"task": "submit 50002"}}""", """
                {"agentName": "done", "arguments": {"response": "6 h added. Please confirm submitting 50002."}}""");
        model("fast").specialist(
                ScriptedChatModel.toolCall("abc_submit_timesheet", SUBMIT),
                ScriptedChatModel.envelope("needs_confirmation", "Proposed: submit 50002."));

        AssistantReply reply = assistant.confirmActions(DEMO, List.of(add.id()), null)
                .result().get(10, TimeUnit.SECONDS);

        assertThat(ctx.getBean(ActionService.class).find(add.id()).orElseThrow().status())
                .isEqualTo(ActionStatus.EXECUTED);
        assertThat(reply.proposedActions()).singleElement().satisfies(next -> {
            assertThat(next.toolName()).isEqualTo("abc_submit_timesheet");
            assertThat(next.status()).isEqualTo(ActionStatus.PROPOSED);
            assertThat(next.changeSetId()).isNotEqualTo(add.changeSetId());
        });
        assertThat(status("50002")).as("proposed, not yet run").isEqualTo("DRAFT");
    }
}
