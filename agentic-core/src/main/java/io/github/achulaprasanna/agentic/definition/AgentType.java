package io.github.achulaprasanna.agentic.definition;

import java.util.Locale;

/** Kind of agent a definition file describes. */
public enum AgentType {
    /** The single LLM supervisor that routes to all other agents. */
    SUPERVISOR,
    /** An LLM agent built from the definition file alone (system prompt = file body). */
    SPECIALIST,
    /** A Java agent: a Spring bean implementing {@code CustomAgent}, described by the definition file. */
    CUSTOM;

    public static AgentType parse(String value) {
        if (value == null) {
            throw new IllegalArgumentException("missing 'type'");
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "unknown type '" + value + "' (expected supervisor | specialist | custom)");
        }
    }
}
