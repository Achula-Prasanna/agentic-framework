package io.github.achulaprasanna.agentic.system;

/**
 * The framework's own prompt templates, loaded with each agent graph from the prompt files (framework defaults in
 * {@code META-INF/agentic/prompts/}, overridable by the host), so edits apply on reload.
 *
 * @param conversationSummary {@code conversation-summary}: {@code {{summary}}}, {@code {{turns}}}, {@code {{maxTokens}}}
 * @param actionOutcome       {@code action-outcome}: what the supervisor is told after the user decided on a proposed
 *                            action; {@code {{decision}}}, {@code {{summary}}}, {@code {{status}}}, {@code {{outcome}}}
 */
public record FrameworkPrompts(String conversationSummary, String actionOutcome) {}
