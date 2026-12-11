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
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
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
 *   <li><b>Propose</b> (inside a specialist's tool call): check the arguments' shape, describe the action
 *       ({@link ActionPreconditions}), supersede the conversation's open proposal, store it, audit it. The model gets
 *       facts back (awaiting confirmation, id, summary, expiry); nothing has run.</li>
 *   <li><b>Decide</b> (the user's click, before a turn starts): only the proposing user, only while open and not
 *       expired, exactly once (an atomic store transition).</li>
 *   <li><b>Execute</b> (in the confirmation turn): permission re-checked with the {@link ToolAccessPolicy} beans,
 *       data version re-checked, then the tool runs once, as the user, with no retry. The outcome is stored and
 *       audited and goes to the model as data.</li>
 * </ol>
 * Expiry is applied when an action is read, so no timer is needed.
 */
public class ActionService implements WriteProposals {

    private static final Logger LOG = LoggerFactory.getLogger(ActionService.class);
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    public enum Decision {
        CONFIRM,
        CANCEL
    }

    private final ToolCatalog catalog;
    private final WriteCapability capability;
    private final PendingActionStore store;
    private final AuditStore audit;
    private final Supplier<List<ActionPreconditions>> preconditions;
    private final Supplier<List<ToolAccessPolicy>> policies;
    private final Clock clock;
    private final ActionSettings settings;
    private volatile BiConsumer<String, PendingAction> proposalListener = (conversationId, action) -> {};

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

    @Override
    public String propose(String agentId, CatalogTool tool, String arguments, InvocationContext context) {
        RequestContext caller = caller(context);
        Map<String, Object> args = checkedArguments(tool.specification(), arguments);
        ActionPreconditions.Details details = preconditionsFor(tool.name())
                .map(p -> p.describe(tool.name(), args, caller))
                .orElseGet(() -> new ActionPreconditions.Details(tool.name() + " " + arguments, List.of(), null));
        Instant now = clock.instant();
        supersedeOpen(caller.conversationId(), now);
        PendingAction action = new PendingAction(UUID.randomUUID().toString(), caller.conversationId(),
                caller.user().userId(), agentId, tool.name(), arguments, details.summary(), details.entities(),
                details.version(), now, now.plus(settings.ttl()), ActionStatus.PROPOSED, null, null);
        store.insert(action);
        audit.append(AuditEvent.of(now, action, details.summary()));
        proposalListener.accept(caller.conversationId(), action);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "awaiting_confirmation");
        result.put("executed", false);
        result.put("actionId", action.id());
        result.put("summary", action.summary());
        result.put("expiresAt", action.expiresAt().toString());
        return JSON.writeValueAsString(result);
    }

    /** One open proposal per conversation: a new one supersedes the previous. */
    private void supersedeOpen(String conversationId, Instant now) {
        open(conversationId).ifPresent(previous -> {
            PendingAction superseded = previous.with(ActionStatus.SUPERSEDED, now, "replaced by a newer proposal");
            if (store.transition(previous.id(), ActionStatus.PROPOSED, superseded)) {
                audit.append(AuditEvent.of(now, superseded, superseded.outcome()));
            }
        });
    }

    // ---- decide ----

    /**
     * Records the user's decision on an open action, exactly once.
     *
     * @return the action as {@code CONFIRMED} or {@code CANCELLED}
     * @throws ActionNotOpenException if it is unknown, someone else's, expired or already decided
     */
    public PendingAction decide(String actionId, RequestContext caller, Decision decision) {
        PendingAction action = readable(actionId);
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
        ActionStatus target = decision == Decision.CONFIRM ? ActionStatus.CONFIRMED : ActionStatus.CANCELLED;
        Instant now = clock.instant();
        PendingAction decided = action.with(target, now,
                decision == Decision.CANCEL ? "cancelled by the user" : null);
        if (!action.status().isOpen() || !store.transition(actionId, ActionStatus.PROPOSED, decided)) {
            ActionStatus current = store.find(actionId).map(PendingAction::status).orElse(action.status());
            throw new ActionNotOpenException(ActionNotOpenException.Reason.ALREADY_DECIDED, current,
                    "action " + actionId + " is already " + current.name().toLowerCase());
        }
        audit.append(AuditEvent.of(now, decided, decided.outcome()));
        return decided;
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

    // ---- execute ----

    /**
     * Executes a confirmed action once, as the confirming user: permission and data version are checked again first.
     * Never retried.
     *
     * @return the action in its final status, with the outcome
     */
    public PendingAction execute(String actionId, RequestContext caller) {
        PendingAction confirmed = store.find(actionId)
                .filter(a -> a.status() == ActionStatus.CONFIRMED)
                .orElseThrow(() -> new IllegalStateException("action " + actionId + " is not confirmed"));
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
        CatalogTool tool = catalog.tools().stream().filter(t -> t.name().equals(confirmed.toolName())).findFirst()
                .orElse(null);
        if (tool == null) {
            return finish(executing, ActionStatus.FAILED, "the tool is no longer available");
        }
        if (!permitted(confirmed, tool, caller)) {
            return finish(executing, ActionStatus.DENIED, "you no longer have permission for this action");
        }
        Map<String, Object> args = checkedArguments(tool.specification(), confirmed.arguments());
        Optional<String> stale = preconditionsFor(tool.name())
                .flatMap(p -> p.staleReason(tool.name(), args, caller, confirmed.version()));
        if (stale.isPresent()) {
            return finish(executing, ActionStatus.STALE, stale.get());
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

    /** The conversation's open action, if any (expired ones are marked expired first). */
    public Optional<PendingAction> open(String conversationId) {
        return recent(conversationId, Integer.MAX_VALUE).stream().filter(a -> a.status().isOpen()).findFirst();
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
