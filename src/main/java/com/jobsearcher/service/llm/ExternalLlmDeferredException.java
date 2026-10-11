package com.jobsearcher.service.llm;

/**
 * Thrown by {@link LLMAbstractEngine} instead of calling a model when the current request must be
 * answered by an external model (see {@link ExternalLlmContext}). Deliberately an {@link Error}, not
 * an {@code Exception}: handlers wrap LLM calls in broad {@code catch (Exception)} blocks (fallback
 * paths, error markers) that must not swallow or react to a deferral.
 */
public class ExternalLlmDeferredException extends Error {

    private final String prompt;

    public ExternalLlmDeferredException(String prompt) {
        super("LLM request deferred to the external queue", null, false, false);
        this.prompt = prompt;
    }

    /** The fully built prompt the external model must answer. */
    public String getPrompt() { return prompt; }
}
