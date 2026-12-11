package io.github.achulaprasanna.agentic.response;

/**
 * Settings for the specialists' replies ({@link SpecialistResponse}).
 *
 * @param maxTokens     size limit of one reply ({@code agentic.envelope.max-tokens}); every reply stays in the
 *                      supervisor's memory for the rest of the turn
 * @param repairRetries how many times one reply may be sent back in total, for a repair, grounding or the look-up
 *                      reminder ({@code agentic.envelope.repair-retries}); a reply still ungrounded after that ends the
 *                      specialist's part as an error
 */
public record EnvelopeSettings(int maxTokens, int repairRetries) {

    public static final EnvelopeSettings DEFAULTS = new EnvelopeSettings(1500, 2);

    public EnvelopeSettings {
        if (maxTokens < 50) {
            throw new IllegalArgumentException("agentic.envelope.max-tokens must be >= 50");
        }
        if (repairRetries < 0) {
            throw new IllegalArgumentException("agentic.envelope.repair-retries must be >= 0");
        }
    }
}
