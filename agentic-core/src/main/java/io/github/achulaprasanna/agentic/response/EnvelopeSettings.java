package io.github.achulaprasanna.agentic.response;

/**
 * @param maxTokens     size cap of one envelope ({@code agentic.envelope.max-tokens}); each envelope is copied into
 *                      the supervisor's next planning step
 * @param repairRetries how often an invalid or oversized envelope is sent back for repair
 *                      ({@code agentic.envelope.repair-retries}) before Java answers with {@code status=error}
 */
public record EnvelopeSettings(int maxTokens, int repairRetries) {

    public static final EnvelopeSettings DEFAULTS = new EnvelopeSettings(800, 2);

    public EnvelopeSettings {
        if (maxTokens < 50) {
            throw new IllegalArgumentException("agentic.envelope.max-tokens must be >= 50");
        }
        if (repairRetries < 0) {
            throw new IllegalArgumentException("agentic.envelope.repair-retries must be >= 0");
        }
    }
}
