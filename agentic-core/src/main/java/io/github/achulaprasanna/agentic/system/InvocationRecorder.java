package io.github.achulaprasanna.agentic.system;

import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LangChain4j {@link AgentListener} registered on the supervisor and inherited by its sub-agents. Records, per
 * conversation (AgenticScope memory id), which sub-agents were invoked, so the facade can report them.
 */
public class InvocationRecorder implements AgentListener {

    private final String supervisorName;
    private final Map<Object, List<String>> invoked = new ConcurrentHashMap<>();

    public InvocationRecorder(String supervisorName) {
        this.supervisorName = supervisorName;
    }

    @Override
    public void beforeAgentInvocation(AgentRequest request) {
        if (supervisorName.equals(request.agentName())) {
            return;
        }
        Object memoryId = request.agenticScope() == null ? null : request.agenticScope().memoryId();
        if (memoryId != null) {
            invoked.computeIfAbsent(memoryId, k -> new ArrayList<>()).add(request.agentName());
        }
    }

    @Override
    public boolean inheritedBySubagents() {
        return true;
    }

    /** Clears any leftovers for this conversation (call before a new turn). */
    public void reset(Object memoryId) {
        invoked.remove(memoryId);
    }

    /** Returns and clears the agents recorded for this conversation, in invocation order. */
    public List<String> drain(Object memoryId) {
        List<String> names = invoked.remove(memoryId);
        return names == null ? List.of() : List.copyOf(names);
    }
}
