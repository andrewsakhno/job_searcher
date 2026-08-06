package com.jobsearcher.service.llm;

/**
 * One turn in a multi-turn LLM conversation — {@link Role#USER} for the candidate/system context,
 * {@link Role#MODEL} for a reply the model itself produced earlier in the same conversation. Every
 * {@link LLMAbstractEngine} subclass turns a {@code List<ConversationTurn>} into whatever its
 * provider's API expects: {@link LLMGeminiEngine} maps it directly onto Gemini's native
 * {@code contents[].role}, while {@link LLMOllamaEngine} flattens the whole list into one prompt
 * string via {@link LLMAbstractEngine#flattenTurns} since {@code /api/generate} has no multi-turn
 * equivalent. A single-{@code USER}-turn list is exactly what every existing one-shot caller
 * ({@code submit}/{@code submitFrom(String, String)}) already builds internally, so nothing about
 * those call sites changes.
 */
public record ConversationTurn(Role role, String text) {

    public enum Role { USER, MODEL }

    public static ConversationTurn user(String text) {
        return new ConversationTurn(Role.USER, text);
    }

    public static ConversationTurn model(String text) {
        return new ConversationTurn(Role.MODEL, text);
    }
}
