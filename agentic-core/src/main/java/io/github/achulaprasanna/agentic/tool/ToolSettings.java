package io.github.achulaprasanna.agentic.tool;

/**
 * Framework-wide tool defaults.
 *
 * @param maxResultTokens default cap on one tool result ({@code agentic.tools.max-result-tokens}); a tool can set
 *                        its own with {@code abc.maxResultTokens}
 * @param maxToolCalls    default tool-call budget of one agent call ({@code agentic.tools.max-calls}); a definition
 *                        can set its own with {@code limits.maxToolCalls}
 */
public record ToolSettings(int maxResultTokens, int maxToolCalls) {

    public static final ToolSettings DEFAULTS = new ToolSettings(2000, 5);

    public ToolSettings {
        if (maxResultTokens < 1) {
            throw new IllegalArgumentException("maxResultTokens must be >= 1");
        }
        if (maxToolCalls < 1) {
            throw new IllegalArgumentException("maxToolCalls must be >= 1");
        }
    }
}
