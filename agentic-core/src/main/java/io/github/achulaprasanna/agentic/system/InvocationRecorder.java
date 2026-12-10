package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.SpecialistResult;
import io.github.achulaprasanna.agentic.response.SpecialistResponse;
import io.github.achulaprasanna.agentic.model.CurrentAgent;
import dev.langchain4j.agentic.observability.AgentInvocationError;
import dev.langchain4j.agentic.observability.BeforeAgentToolExecution;
import dev.langchain4j.agentic.scope.AgenticScope;
import io.github.achulaprasanna.agentic.execution.TurnEvent;
import java.util.function.BiConsumer;
import dev.langchain4j.agentic.observability.AgentResponse;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LangChain4j {@link AgentListener} registered on the supervisor and inherited by its sub-agents. Records, per
 * conversation (AgenticScope memory id), which sub-agents were invoked and the envelopes specialists returned, so
 * the facade can report them.
 */
public class InvocationRecorder implements AgentListener {

    private final String supervisorName;
    private final Map<Object, List<String>> invoked = new ConcurrentHashMap<>();
    private final Map<Object, List<SpecialistResult>> results = new ConcurrentHashMap<>();
    /** Receives "agent started" and "tool started" events, by conversation id (the AgenticScope's memory id). */
    private volatile BiConsumer<Object, TurnEvent> progress = (memoryId, event) -> {};

    public InvocationRecorder(String supervisorName) {
        this.supervisorName = supervisorName;
    }

    @Override
    public void beforeAgentInvocation(AgentRequest request) {
        CurrentAgent.enter(request.agentName());
        if (supervisorName.equals(request.agentName())) {
            return;
        }
        Object memoryId = request.agenticScope() == null ? null : request.agenticScope().memoryId();
        if (memoryId != null) {
            progress.accept(memoryId, new TurnEvent(request.agentName(), null));
        }
        if (memoryId != null) {
            invoked.computeIfAbsent(memoryId, k -> new ArrayList<>()).add(request.agentName());
        }
    }

    @Override
    public void afterAgentInvocation(AgentResponse response) {
        CurrentAgent.exit();
        Object memoryId = response.agenticScope() == null ? null : response.agenticScope().memoryId();
        if (response.output() instanceof SpecialistResponse envelope) {
            recordResult(memoryId, response.agentName(), envelope);
        }
    }

    /**
     * Records an envelope. Also called by the supervisor's error handler for the {@code status=error} envelope it
     * substitutes: LangChain4j doesn't notify listeners of a result returned by an error handler.
     */
    void recordResult(Object memoryId, String agentName, SpecialistResponse envelope) {
        if (memoryId != null) {
            results.computeIfAbsent(memoryId, k -> new ArrayList<>()).add(new SpecialistResult(agentName, envelope));
        }
    }

    @Override
    public void beforeAgentToolExecution(BeforeAgentToolExecution execution) {
        AgenticScope scope = execution.agenticScope();
        if (scope != null && scope.memoryId() != null) {
            progress.accept(scope.memoryId(), new TurnEvent(execution.agentInstance().name(),
                    execution.toolExecution().request().name()));
        }
    }

    /** Where progress events go (set by {@code AgenticAssistant} before each turn). */
    public void progressSink(BiConsumer<Object, TurnEvent> sink) {
        this.progress = sink;
    }

    @Override
    public void onAgentInvocationError(AgentInvocationError error) {
        CurrentAgent.exit();
    }

    @Override
    public boolean inheritedBySubagents() {
        return true;
    }

    /** Clears any leftovers for this conversation (call before a new turn). */
    public void reset(Object memoryId) {
        invoked.remove(memoryId);
        results.remove(memoryId);
    }

    /** Returns and clears the agents recorded for this conversation, in invocation order. */
    public List<String> drain(Object memoryId) {
        List<String> names = invoked.remove(memoryId);
        return names == null ? List.of() : List.copyOf(names);
    }

    /** Returns and clears the specialist envelopes recorded for this conversation, in order. */
    public List<SpecialistResult> drainResults(Object memoryId) {
        List<SpecialistResult> list = results.remove(memoryId);
        return list == null ? List.of() : List.copyOf(list);
    }
}
