package io.github.achulaprasanna.agentic.memory;

/**
 * The rolling summary (L2) of a conversation's older turns.
 *
 * @param text        the summary, written by the summarizer model
 * @param throughTurn the last turn it covers; later turns are still shown verbatim
 */
public record ConversationSummary(String text, int throughTurn) {}
