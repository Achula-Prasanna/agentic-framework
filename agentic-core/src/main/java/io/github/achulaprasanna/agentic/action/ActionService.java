package io.github.achulaprasanna.agentic.action;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.exception.ToolErrorVisibleToLlm;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.LangChain4jManaged;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.ToolExecutionResult;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolAccessPolicy;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import io.github.achulaprasanna.agentic.tool.WriteCapability;
import io.github.achulaprasanna.agentic.tool.WriteProposals;
import io.github.achulaprasanna.agentic.tool.WriteProposals.Proposal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Human in the loop for tools that change data. It is the only part of the framework that can execute them: it holds
 * the tool catalog's {@link WriteCapability}. The lifecycle ({@link ActionStatus}):
 * <ol>
 *   <li><b>Propose</b> (inside a specialist's tool call): check the arguments' shape, describe the change
 *       ({@link ActionPreconditions}), add it to the turn's <b>change set</b>, store it, audit it. Every change
 *       proposed in one turn joins the same set (the first one supersedes the conversation's open set); the same change
 *       proposed twice in a turn is recorded once; a set holds at most {@link ActionSettings#maxChanges()}. The model
 *       gets facts back (awaiting confirmation, id, summary, expiry); nothing has run.</li>
 *   <li><b>Decide</b> (the user's click, before a turn starts): on a whole change set at once, by the proposing user
 *       only, while open and not expired, exactly once. Confirming names the changes to run; the set's other open
 *       changes are cancelled. All or nothing: atomic store transitions, undone if any of them loses a race.</li>
 *   <li><b>Execute</b> (in the confirmation turn, one change at a time, in proposal order): permission re-checked with
 *       the {@link ToolAccessPolicy} beans, data version re-checked, then the tool runs once, as the user, with no
 *       retry. The outcome is stored and audited and goes to the model as data. The caller stops at the first change
 *       that is not carried out and {@link #skip skips} the rest.</li>
 * </ol>
 * Expiry is applied when an action is read, so no timer is needed.
 */
public class ActionService implements WriteProposals {

    private static final Logger LOG = LoggerFactory.getLogger(ActionService.class);
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final ToolCatalog catalog;
    private final WriteCapability capability;
    private final PendingActionStore store;
    private final AuditStore audit;
    private final Supplier<List<ActionPreconditions>> preconditions;
    private final Supplier<List<ToolAccessPolicy>> policies;
    private final Clock clock;
    private final ActionSettings settings;
    private volatile BiConsumer<String, PendingAction> proposalListener = (conversationId, action) -> {};
    /** The change set each conversation's running turn is filling; see {@link #newChangeSet}. */
    private final Map<String, ChangeSetInProgress> changeSets = new ConcurrentHashMap<>();
    /** Serializes proposals per conversation, so the duplicate check and the size limit hold. */
    private final Map<String, Object> proposalLocks = new ConcurrentHashMap<>();

    /** The change set a turn is filling: its id, its expiry (shared by all its changes) and how many it holds. */
    private record ChangeSetInProgress(String id, Instant expiresAt, int size) {
        ChangeSetInProgress plusOne() {
            return new ChangeSetInProgress(id, expiresAt, size + 1);
        }
    }

    public ActionService(
            ToolCatalog catalog,
            PendingActionStore store,
            AuditStore audit,
            Supplier<List<ActionPreconditions>> preconditions,
            Supplier<List<ToolAccessPolicy>> policies,
            Clock clock,
            ActionSettings settings) {
        this.catalog = catalog;
        this.capability = catalog.grantWriteCapability();
        this.store = store;
        this.audit = audit;
        this.preconditions = preconditions;
        this.policies = policies;
        this.clock = clock;
        this.settings = settings;
    }

    /** Told about every new proposal (by conversation id), e.g. to put it into the turn's reply and events. */
    public void onProposal(BiConsumer<String, PendingAction> listener) {
        this.proposalListener = listener;
    }

    // ---- propose ----

    /**
     * Proposals from now on in this conversation form a new change set. Called when a turn starts; the set's first
     * proposal supersedes the conversation's open change set.
     */
    public void newChangeSet(String conversationId) {
        changeSets.remove(conversationId);
    }

    @Override
    public Proposal propose(String agentId, CatalogTool tool, String arguments, InvocationContext context) {
        RequestContext caller = caller(context);
        String conversationId = caller.conversationId();
        Map<String, Object> args = checkedArguments(tool.specification(), arguments);
        synchronized (proposalLocks.computeIfAbsent(conversationId, k -> new Object())) {
            ChangeSetInProgress set = joinableChangeSet(conversationId);
            if (set != null) {
                Optional<PendingAction> same = sameChange(conversationId, set.id(), tool.name(), args);
                if (same.isPresent()) {
                    return new Proposal(resultForModel(same.get(),
                            "already proposed in this change set; it was not added again"), false);
                }
                if (set.size() >= settings.maxChanges()) {
                    throw new ToolFailure("too_many_changes", "At most " + settings.maxChanges() + " changes can be "
                            + "proposed together, so this one was not proposed. List it in your findings under gaps "
                            + "as a change to propose after the user decided on the others.");
                }
            }
            // the host's checks run before anything changes: a refused first proposal leaves the open set alone
            ActionPreconditions.Details details = preconditionsFor(tool.name())
                    .map(p -> p.describe(tool.name(), args, caller))
                    .orElseGet(() -> new ActionPreconditions.Details(tool.name() + " " + arguments, List.of(), null));
            Instant now = clock.instant();
            if (set == null) {
                supersedeOpen(conversationId, now);
                set = new ChangeSetInProgress(UUID.randomUUID().toString(), now.plus(settings.ttl()), 0);
            }
            PendingAction action = new PendingAction(UUID.randomUUID().toString(), conversationId, set.id(),
                    set.size() + 1, caller.user().userId(), agentId, tool.name(), arguments, details.summary(),
                    details.entities(), details.version(), now, set.expiresAt(), ActionStatus.PROPOSED, null, null);
            store.insert(action);
            changeSets.put(conversationId, set.plusOne());
            audit.append(AuditEvent.of(now, action, details.summary()));
            proposalListener.accept(conversationId, action);
            return new Proposal(resultForModel(action, null), true);
        }
    }

    @Override
    public int maxChanges() {
        return settings.maxChanges();
    }

    /** The set the running turn is filling, unless the user already decided on it (then a new one starts). */
    private ChangeSetInProgress joinableChangeSet(String conversationId) {
        ChangeSetInProgress set = changeSets.get(conversationId);
        if (set == null) {
            return null;
        }
        boolean open = store.changeSet(conversationId, set.id()).stream()
                .map(this::expireIfDue)
                .allMatch(a -> a.status().isOpen());
        return open ? set : null;
    }

    /** The same tool with the same arguments, already in the set (e.g. a specialist briefed twice, or a repair). */
    private Optional<PendingAction> sameChange(String conversationId, String changeSetId, String toolName,
            Map<String, Object> args) {
        return store.changeSet(conversationId, changeSetId).stream()
                .filter(a -> a.toolName().equals(toolName))
                .filter(a -> args.equals(parsedArguments(a.arguments())))
                .findFirst();
    }

    private static Map<String, Object> parsedArguments(String arguments) {
        try {
            Object parsed = JSON.readValue(arguments == null || arguments.isBlank() ? "{}" : arguments, Object.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = parsed instanceof Map<?, ?> ? (Map<String, Object>) parsed : Map.of();
            return map;
        } catch (JacksonException e) {
            return Map.of();
        }
    }

    private static String resultForModel(PendingAction action, String note) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "awaiting_confirmation");
        result.put("executed", false);
        result.put("actionId", action.id());
        result.put("summary", action.summary());
        result.put("expiresAt", action.expiresAt().toString());
        if (note != null) {
            result.put("note", note);
        }
        return JSON.writeValueAsString(result);
    }

    /** One open change set per conversation: a new one supersedes every change still open. */
    private void supersedeOpen(String conversationId, Instant now) {
        openChanges(conversationId).forEach(previous -> {
            PendingAction superseded = previous.with(ActionStatus.SUPERSEDED, now, "replaced by a newer proposal");
            if (store.transition(previous.id(), ActionStatus.PROPOSED, superseded)) {
                audit.append(AuditEvent.of(now, superseded, superseded.outcome()));
            }
        });
    }

    // ---- decide ----

    /**
     * The user confirmed changes of one change set: these run; the set's other open changes are cancelled (left out
     * by the user). Recorded exactly once, for all of them or for none.
     *
     * @param actionIds the changes to run, all from the same change set
     * @return the changes decided by this call, in position order: {@code CONFIRMED} or {@code CANCELLED}
     * @throws ActionNotOpenException if one is unknown, someone else's, expired or already decided (e.g. a second
     *     click); nothing is recorded
     * @throws IllegalArgumentException if no id is given or they belong to different change sets
     */
    public List<PendingAction> confirm(Collection<String> actionIds, RequestContext caller) {
        Set<String> chosen = new LinkedHashSet<>(actionIds);
        if (chosen.isEmpty()) {
            throw new IllegalArgumentException("no action to confirm");
        }
        return decide(chosen, chosen, caller, "left out when the user confirmed the rest of its change set");
    }

    /**
     * The user cancelled a change set: every open change of the set {@code actionId} belongs to is cancelled.
     *
     * @return the changes cancelled by this call, in position order
     * @throws ActionNotOpenException if the action is unknown, someone else's, expired or already decided
     */
    public List<PendingAction> cancel(String actionId, RequestContext caller) {
        return decide(Set.of(actionId), Set.of(), caller, "cancelled by the user");
    }

    private List<PendingAction> decide(Set<String> named, Set<String> toConfirm, RequestContext caller,
            String cancelReason) {
        List<PendingAction> actions = named.stream().map(this::readable).toList();
        actions.forEach(a -> checkDecidable(a, caller));
        String changeSetId = actions.get(0).changeSetId();
        if (actions.stream().anyMatch(a -> !a.changeSetId().equals(changeSetId))) {
            throw new IllegalArgumentException("the actions " + named + " belong to different change sets");
        }
        Instant now = clock.instant();
        List<PendingAction> open = store.changeSet(caller.conversationId(), changeSetId).stream()
                .map(this::expireIfDue)
                .filter(a -> a.status().isOpen())
                .toList();
        List<PendingAction[]> applied = new ArrayList<>(); // {before, after}, to undo if a later one loses a race
        for (PendingAction action : open) {
            boolean confirmed = toConfirm.contains(action.id());
            PendingAction decided = action.with(confirmed ? ActionStatus.CONFIRMED : ActionStatus.CANCELLED, now,
                    confirmed ? null : cancelReason);
            if (!store.transition(action.id(), ActionStatus.PROPOSED, decided)) {
                applied.forEach(pair -> store.transition(pair[1].id(), pair[1].status(), pair[0]));
                ActionStatus current = store.find(action.id()).map(PendingAction::status).orElse(action.status());
                throw new ActionNotOpenException(ActionNotOpenException.Reason.ALREADY_DECIDED, current,
                        "action " + action.id() + " is already " + current.name().toLowerCase(Locale.ROOT));
            }
            applied.add(new PendingAction[] {action, decided});
        }
        if (applied.stream().noneMatch(pair -> named.contains(pair[1].id()))) {
            // the named actions were open when checked, but another decision took the whole set meanwhile
            throw new ActionNotOpenException(ActionNotOpenException.Reason.ALREADY_DECIDED, null,
                    "the actions " + named + " were decided meanwhile");
        }
        applied.forEach(pair -> audit.append(AuditEvent.of(now, pair[1], pair[1].outcome())));
        return applied.stream().map(pair -> pair[1]).toList();
    }

    private void checkDecidable(PendingAction action, RequestContext caller) {
        String actionId = action.id();
        if (!action.conversationId().equals(caller.conversationId())) {
            throw new ActionNotOpenException(ActionNotOpenException.Reason.NOT_FOUND, null,
                    "no action " + actionId + " in conversation " + caller.conversationId());
        }
        if (!action.userId().equals(caller.user().userId())) {
            throw new ActionNotOpenException(ActionNotOpenException.Reason.NOT_YOURS, action.status(),
                    "action " + actionId + " was proposed to another user");
        }
        if (action.status() == ActionStatus.EXPIRED) {
            throw new ActionNotOpenException(ActionNotOpenException.Reason.EXPIRED, action.status(),
                    "action " + actionId + " expired at " + action.expiresAt());
        }
        if (!action.status().isOpen()) {
            throw new ActionNotOpenException(ActionNotOpenException.Reason.ALREADY_DECIDED, action.status(),
                    "action " + actionId + " is already " + action.status().name().toLowerCase(Locale.ROOT));
        }
    }

    /** A confirmation whose turn could not start (e.g. the conversation was busy): the action is open again. */
    public void reopen(String actionId) {
        store.find(actionId).ifPresent(action -> {
            PendingAction reopened = action.with(ActionStatus.PROPOSED, clock.instant(), null);
            if (store.transition(actionId, ActionStatus.CONFIRMED, reopened)) {
                audit.append(AuditEvent.of(clock.instant(), reopened, "confirmation could not start; open again"));
            }
        });
    }

    /**
     * The turn that proposed this action did not complete (failed, cancelled, timed out), so the user never saw the
     * proposal: it can't be confirmed any more. No effect unless it is still {@code PROPOSED}.
     */
    public void withdraw(String actionId, String reason) {
        store.find(actionId).ifPresent(action -> {
            PendingAction withdrawn = action.with(ActionStatus.WITHDRAWN, clock.instant(), reason);
            if (store.transition(actionId, ActionStatus.PROPOSED, withdrawn)) {
                audit.append(AuditEvent.of(clock.instant(), withdrawn, reason));
            }
        });
    }

    /**
     * A confirmed change that will not run, because an earlier change in its set was not carried out. No effect unless
     * it is still {@code CONFIRMED}.
     *
     * @return the action as it is now
     */
    public PendingAction skip(String actionId, String reason) {
        PendingAction action = store.find(actionId)
                .orElseThrow(() -> new IllegalStateException("no action " + actionId));
        Instant now = clock.instant();
        PendingAction skipped = action.with(ActionStatus.SKIPPED, now, reason);
        if (store.transition(actionId, ActionStatus.CONFIRMED, skipped)) {
            audit.append(AuditEvent.of(now, skipped, reason));
            return skipped;
        }
        return store.find(actionId).orElse(action);
    }

    // ---- execute ----

    /**
     * Runs one write so that it can't be interrupted halfway. In a turn this is {@code TurnHandle::uninterruptibly}:
     * a cancel waits for the write, then takes effect (the guard throws), and the changes not yet run stay
     * {@code CONFIRMED} for the caller to reopen.
     */
    @FunctionalInterface
    public interface WriteGuard {
        PendingAction run(Supplier<PendingAction> write);

        /** No turn around the writes (tests, batch jobs): run directly. */
        WriteGuard DIRECT = Supplier::get;
    }

    /**
     * Executes the confirmed changes of one change set, in the order given (position order), each once, as the
     * confirming user, never retried.
     * <ol>
     *   <li>The data each change is based on is checked for all of them <b>before the first write</b>: if any changed
     *       since the proposal, nothing runs (that change is {@code STALE}, or {@code FAILED} if the check itself
     *       failed). So the set's own writes never make its later changes look stale.</li>
     *   <li>Then each change: permission re-checked ({@code DENIED}), then the tool runs ({@code EXECUTED} or
     *       {@code FAILED}).</li>
     *   <li>Once a change is not carried out, the ones after it are {@code SKIPPED}: a later change may rely on an
     *       earlier one (submit a time sheet after adding its hours), and the framework can't tell which do.</li>
     * </ol>
     *
     * @return the changes in their final status, in order
     */
    public List<PendingAction> executeConfirmed(List<String> actionIds, RequestContext caller, WriteGuard guard) {
        List<PendingAction> confirmed = actionIds.stream()
                .map(id -> store.find(id)
                        .filter(a -> a.status() == ActionStatus.CONFIRMED)
                        .orElseThrow(() -> new IllegalStateException("action " + id + " is not confirmed")))
                .toList();
        List<PendingAction> done = new ArrayList<>();
        PendingAction notCarriedOut = notCurrent(confirmed, caller).orElse(null);
        for (PendingAction change : confirmed) {
            if (notCarriedOut != null) {
                done.add(notCarriedOut.id().equals(change.id())
                        ? notCarriedOut
                        : skip(change.id(), "not run, because change " + notCarriedOut.position()
                                + " of the same set was not carried out"));
                continue;
            }
            PendingAction result = guard.run(() -> execute(change, caller));
            done.add(result);
            if (result.status() != ActionStatus.EXECUTED) {
                notCarriedOut = result;
            }
        }
        return done;
    }

    /** The first change whose data changed since its proposal, now {@code STALE} (or {@code FAILED}), if any. */
    private Optional<PendingAction> notCurrent(List<PendingAction> confirmed, RequestContext caller) {
        for (PendingAction change : confirmed) {
            Optional<String> problem;
            ActionStatus status = ActionStatus.STALE;
            try {
                CatalogTool tool = tool(change.toolName());
                problem = tool == null ? Optional.empty() : preconditionsFor(tool.name()).flatMap(p -> p.staleReason(
                        tool.name(), checkedArguments(tool.specification(), change.arguments()), caller,
                        change.version()));
            } catch (RuntimeException e) {
                status = ActionStatus.FAILED;
                problem = Optional.of(e instanceof ToolFailure
                        ? e.getMessage()
                        : "checking the data before the change failed because of an internal error");
                if (!(e instanceof ToolFailure)) {
                    LOG.error("Action {} ({}): the data check failed", change.id(), change.toolName(), e);
                }
            }
            if (problem.isPresent()) {
                Instant now = clock.instant();
                PendingAction notRun = change.with(status, now, problem.get());
                store.transition(change.id(), ActionStatus.CONFIRMED, notRun);
                audit.append(AuditEvent.of(now, notRun, notRun.outcome()));
                return Optional.of(notRun);
            }
        }
        return Optional.empty();
    }

    /** One confirmed change: permission re-checked, then the tool runs once. Never leaves it {@code EXECUTING}. */
    private PendingAction execute(PendingAction confirmed, RequestContext caller) {
        String actionId = confirmed.id();
        Instant now = clock.instant();
        PendingAction executing = confirmed.with(ActionStatus.EXECUTING, now, null);
        if (!store.transition(actionId, ActionStatus.CONFIRMED, executing)) {
            throw new IllegalStateException("action " + actionId + " is already being executed");
        }
        audit.append(AuditEvent.of(now, executing, null));
        try {
            return run(executing, confirmed, caller);
        } catch (RuntimeException e) {
            // whatever happens, the action never stays EXECUTING
            if (e instanceof ToolFailure) {
                LOG.warn("Action {} ({}) not carried out: {}", actionId, confirmed.toolName(), e.getMessage());
            } else {
                LOG.error("Action {} ({}) failed before or around its write", actionId, confirmed.toolName(), e);
            }
            return finish(executing, ActionStatus.FAILED, e instanceof ToolFailure f
                    ? f.getMessage()
                    : "the change failed because of an internal error; whether it was applied is unknown");
        }
    }

    private PendingAction run(PendingAction executing, PendingAction confirmed, RequestContext caller) {
        String actionId = confirmed.id();
        CatalogTool tool = tool(confirmed.toolName());
        if (tool == null) {
            return finish(executing, ActionStatus.FAILED, "the tool is no longer available");
        }
        if (!permitted(confirmed, tool, caller)) {
            return finish(executing, ActionStatus.DENIED, "you no longer have permission for this action");
        }
        try {
            ToolExecutionResult result = catalog.writeExecutor(tool.name(), capability)
                    .executeWithContext(ToolExecutionRequest.builder()
                            .id(actionId).name(tool.name()).arguments(confirmed.arguments()).build(),
                            contextFor(caller));
            return finish(executing, result.isError() ? ActionStatus.FAILED : ActionStatus.EXECUTED,
                    result.resultText());
        } catch (ToolFailure e) {
            return finish(executing, ActionStatus.FAILED, e.getMessage());
        } catch (RuntimeException e) {
            Throwable visible = e;
            while (visible != null && !(visible instanceof ToolErrorVisibleToLlm)) {
                visible = visible.getCause();
            }
            if (visible instanceof ToolErrorVisibleToLlm v) {
                return finish(executing, ActionStatus.FAILED, v.messageForLlm());
            }
            if (Thread.currentThread().isInterrupted()) {
                return finish(executing, ActionStatus.FAILED,
                        "interrupted while running; whether the change was applied is unknown");
            }
            LOG.error("Action {} ({}) failed", actionId, tool.name(), e);
            return finish(executing, ActionStatus.FAILED, "the change failed because of an internal error");
        }
    }

    private CatalogTool tool(String name) {
        return catalog.tools().stream().filter(t -> t.name().equals(name)).findFirst().orElse(null);
    }

    private boolean permitted(PendingAction action, CatalogTool tool, RequestContext caller) {
        List<CatalogTool> remaining = List.of(tool);
        for (ToolAccessPolicy policy : policies.get()) {
            try {
                remaining = policy.permitted(action.agentId(), remaining, caller);
            } catch (RuntimeException e) {
                LOG.error("ToolAccessPolicy {} failed while re-checking action {}; denied",
                        policy.getClass().getName(), action.id(), e);
                return false;
            }
            if (remaining == null || !remaining.contains(tool)) {
                return false;
            }
        }
        return true;
    }

    private PendingAction finish(PendingAction executing, ActionStatus status, String outcome) {
        Instant now = clock.instant();
        PendingAction done = executing.with(status, now, outcome);
        store.transition(executing.id(), ActionStatus.EXECUTING, done);
        audit.append(AuditEvent.of(now, done, outcome));
        return done;
    }

    // ---- read ----

    /**
     * The conversation's open changes, waiting for the user, in position order: at most one change set (expired ones
     * are marked expired first).
     */
    public List<PendingAction> openChanges(String conversationId) {
        List<PendingAction> open = new ArrayList<>(recent(conversationId, Integer.MAX_VALUE).stream()
                .filter(a -> a.status().isOpen())
                .toList());
        Collections.reverse(open);
        return List.copyOf(open);
    }

    /** The changes of one change set, in position order. */
    public List<PendingAction> changeSet(String conversationId, String changeSetId) {
        return store.changeSet(conversationId, changeSetId).stream().map(this::expireIfDue).toList();
    }

    /** The conversation's latest actions, newest first (expired ones are marked expired first). */
    public List<PendingAction> recent(String conversationId, int limit) {
        return store.recent(conversationId, limit).stream().map(this::expireIfDue).toList();
    }

    public Optional<PendingAction> find(String actionId) {
        return store.find(actionId).map(this::expireIfDue);
    }

    public List<AuditEvent> trail(String actionId) {
        return audit.trail(actionId);
    }

    public ActionSettings settings() {
        return settings;
    }

    /** Forgets a conversation's actions (the conversation ended or was idle too long). */
    public void release(String conversationId) {
        changeSets.remove(conversationId);
        proposalLocks.remove(conversationId);
        store.release(conversationId);
    }

    private PendingAction readable(String actionId) {
        return find(actionId).orElseThrow(() -> new ActionNotOpenException(
                ActionNotOpenException.Reason.NOT_FOUND, null, "no action " + actionId));
    }

    private PendingAction expireIfDue(PendingAction action) {
        Instant now = clock.instant();
        if (!action.isExpiredAt(now)) {
            return action;
        }
        PendingAction expired = action.with(ActionStatus.EXPIRED, now, "not confirmed before " + action.expiresAt());
        if (store.transition(action.id(), ActionStatus.PROPOSED, expired)) {
            audit.append(AuditEvent.of(now, expired, expired.outcome()));
            return expired;
        }
        return store.find(action.id()).orElse(action);
    }

    // ---- helpers ----

    private Optional<ActionPreconditions> preconditionsFor(String toolName) {
        return preconditions.get().stream().filter(p -> p.appliesTo(toolName)).findFirst();
    }

    /** The arguments as an object, with no unknown and no missing required parameters (shape only). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> checkedArguments(ToolSpecification spec, String arguments) {
        Object parsed;
        try {
            parsed = JSON.readValue(arguments == null || arguments.isBlank() ? "{}" : arguments, Object.class);
        } catch (JacksonException e) {
            throw new ToolFailure("invalid_arguments", "the arguments are not valid JSON");
        }
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new ToolFailure("invalid_arguments", "the arguments must be a JSON object");
        }
        JsonObjectSchema params = spec.parameters();
        Set<String> known = params == null || params.properties() == null ? Set.of() : params.properties().keySet();
        Set<String> unknown = new TreeSet<>((Set<String>) map.keySet());
        unknown.removeAll(known);
        if (!unknown.isEmpty()) {
            throw new ToolFailure("invalid_arguments", "unknown parameter(s) " + unknown + "; expected " + known);
        }
        List<String> required = params == null || params.required() == null ? List.of() : params.required();
        List<String> missing = required.stream().filter(r -> map.get(r) == null).toList();
        if (!missing.isEmpty()) {
            throw new ToolFailure("invalid_arguments", "missing required parameter(s) " + missing);
        }
        return (Map<String, Object>) map;
    }

    private static RequestContext caller(InvocationContext context) {
        Object scope = context == null || context.managedParameters() == null
                ? null
                : context.managedParameters().get(AgenticScope.class);
        if (!(scope instanceof AgenticScope)) {
            scope = LangChain4jManaged.current(AgenticScope.class);
        }
        return RequestContext.from((AgenticScope) scope);
    }

    /** The tool runs as the confirming user: it reads the {@link RequestContext} from an ephemeral scope. */
    private static InvocationContext contextFor(RequestContext caller) {
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, caller);
        return InvocationContext.builder().managedParameters(Map.of(AgenticScope.class, scope)).build();
    }
}
