package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.model.ExternalReturnFlag;

/**
 * The JSON envelope an external model must answer with, so every result is machine-parseable
 * whatever the original prompt asked for: {@code {"flag": ..., "data": ..., "clarifications": [...],
 * "message": "..."}}. {@link #wrapPrompt} appends the instruction; {@link #parse} validates the reply.
 */
public final class ExternalLlmEnvelope {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String FIELD_FLAG = "flag";
    private static final String FIELD_DATA = "data";
    private static final String FIELD_CLARIFICATIONS = "clarifications";
    private static final String FIELD_MESSAGE = "message";

    private static final String INSTRUCTION = """


            ---
            RESPONSE FORMAT (mandatory, overrides any output-format instruction above):
            Reply with ONE JSON object and nothing else (no markdown fences, no commentary):
            {"flag": "DONE" | "NEEDS_INPUT" | "CANNOT_COMPLETE" | "ERROR",
             "data": <the exact answer the instructions above asked for: a JSON value, or a string if plain text was asked>,
             "clarifications": [...],  // only with flag NEEDS_INPUT, in the format the instructions above describe
             "message": "..."}         // only with CANNOT_COMPLETE or ERROR: the reason
            Use DONE whenever you can answer; "data" is then required.
            """;

    /** A validated reply. {@code answerText} is the text fed back to the original handler as the "model response". */
    public record Parsed(ExternalReturnFlag flag, String answerText, String message) {}

    private ExternalLlmEnvelope() {}

    public static String wrapPrompt(String prompt) {
        return prompt + INSTRUCTION;
    }

    /** @throws IllegalArgumentException with a model-readable reason when the reply is not a valid envelope. */
    public static Parsed parse(String raw) {
        JsonNode root;
        try {
            root = MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("Result is not valid JSON: " + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Result must be a JSON object with a \"flag\" field");
        }
        JsonNode flagNode = root.get(FIELD_FLAG);
        if (flagNode == null || !flagNode.isTextual()) {
            throw new IllegalArgumentException("Missing \"flag\" (one of DONE, NEEDS_INPUT, CANNOT_COMPLETE, ERROR)");
        }
        ExternalReturnFlag flag;
        try {
            flag = ExternalReturnFlag.valueOf(flagNode.asText().trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown flag \"" + flagNode.asText() + "\"");
        }
        String message = root.hasNonNull(FIELD_MESSAGE) ? root.get(FIELD_MESSAGE).asText() : null;
        switch (flag) {
            case DONE -> {
                JsonNode data = root.get(FIELD_DATA);
                if (data == null || data.isNull()) {
                    throw new IllegalArgumentException("flag DONE requires \"data\"");
                }
                return new Parsed(flag, data.isTextual() ? data.asText() : data.toString(), message);
            }
            case NEEDS_INPUT -> {
                JsonNode clarifications = root.get(FIELD_CLARIFICATIONS);
                if (clarifications == null || !clarifications.isArray() || clarifications.isEmpty()) {
                    throw new IllegalArgumentException("flag NEEDS_INPUT requires a non-empty \"clarifications\" array");
                }
                return new Parsed(flag, MAPPER.createObjectNode().set(FIELD_CLARIFICATIONS, clarifications).toString(), message);
            }
            default -> {
                return new Parsed(flag, null, message);
            }
        }
    }
}
