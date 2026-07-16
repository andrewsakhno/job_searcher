package com.jobsearcher.service.llm;

/** Which {@link LLMAbstractEngine} backs CV-match scoring — selects the active engine (`js_properties` key {@code llm_active_provider}) and identifies each engine's own tab on `/llm-config`. */
public enum LlmProvider {
    GEMINI,
    OLLAMA
}
