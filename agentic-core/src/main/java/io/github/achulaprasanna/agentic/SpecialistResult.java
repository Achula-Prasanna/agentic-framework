package io.github.achulaprasanna.agentic;

import io.github.achulaprasanna.agentic.response.SpecialistResponse;

/**
 * One specialist's envelope from a turn.
 *
 * @param agent    the specialist's id
 * @param response what it returned (or the {@code status=error} envelope Java substituted)
 */
public record SpecialistResult(String agent, SpecialistResponse response) {}
