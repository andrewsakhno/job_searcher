package com.jobsearcher.service.llm;

/**
 * Optional per-call sampling knobs threaded through {@link LLMAbstractEngine#callModel} — {@code null}
 * fields mean "leave the provider's own default", so every existing call site that never passes one
 * (built via {@code null} in {@link LLMAbstractEngine}'s no-options overloads) behaves exactly as
 * before. Introduced for {@code FacebookPostRelevanceService}: its 0-100 score is a judgment task
 * rather than free text, so scoring the same post twice at a provider's default (non-zero) sampling
 * temperature came back with a different score and reason each time — reading as a bug rather than
 * explainable LLM variance. Pinning a low temperature and a fixed seed there makes repeat scoring of
 * the same post converge instead.
 */
public record SamplingOptions(Double temperature, Long seed) {

    public static SamplingOptions of(double temperature, long seed) {
        return new SamplingOptions(temperature, seed);
    }
}
