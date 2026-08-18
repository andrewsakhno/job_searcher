package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.service.llm.ConversationTurn;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-turn LLM dialogue that deepens a {@code DRAFT} knowledge-bank entry — the candidate's raw
 * "preliminary diagnosis" note, whatever produced it: the CV-match "interview me about this skill"
 * widget, the {@code /profile} MANUAL Knowledge Bank form, or the CV-generation clarification chat —
 * into a grounded fact, one turn at a time. Grounded in the vacancy text when the draft has one
 * (MANUAL drafts have no {@code jobId} and so no {@link KnowledgeBankEntry#getVacancyText()}; the
 * prompt simply carries an empty vacancy block in that case).
 * This is the first genuine multi-turn conversation in the codebase: since
 * {@link com.jobsearcher.service.RateLimiterService#enqueuePersisted} turns are separate,
 * asynchronously-polled round-trips (no LLM-side session survives between them), each turn rebuilds
 * the whole conversation from the persisted transcript ({@link KnowledgeBankEntry#getDialogueTranscript()})
 * and replays it as {@link com.jobsearcher.service.llm.ConversationTurn}s (see {@link #buildTurns}) —
 * a provider with a native multi-turn representation (Gemini) sees its own prior replies as genuine
 * {@code model}-role turns; a provider without one (Ollama, which hits {@code /api/generate}, never
 * {@code /api/chat}) flattens the same list into one prompt itself
 * ({@link com.jobsearcher.service.llm.LLMAbstractEngine#flattenTurns}).
 *
 * <p>Deliberately a fixed, deterministic prompt-chain — not an open-ended agent: every turn's reply
 * is constrained to exactly one of two JSON shapes ({@link #parseTurn}), and {@link #MAX_TURNS} is a
 * hard server-side cap that force-finalizes from the transcript without another LLM call, so the
 * model alone can never keep the dialogue open indefinitely. That turn-taking/JSON-shape machinery
 * is code, not configuration; only the prompt <em>text</em> is user-editable (`js_properties` key
 * {@link #PROMPT_KEY}, edited on {@code /cv}, defaulting to {@code default-values.yml}'s
 * {@code kb_dialogue_prompt}) — an edited prompt that stops demanding those two JSON shapes doesn't
 * relax the contract, it just makes every turn unparseable and degrade to
 * {@link #fallbackSummary}. However a dialogue ends (the model decides, the
 * candidate says "stop" in any phrasing, a skipped question, or the hard cap), it only ever produces
 * a proposed {@code summary} — writing {@link KnowledgeBankEntry#getAiAssistantResult()} happens
 * exclusively via {@link KnowledgeBankManager#finalizeDialogue}, on the candidate's explicit confirm.
 */
@Service
public class KnowledgeBankDialogueService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBankDialogueService.class);

    /** Hard safety-net cap on follow-up questions per dialogue — see class javadoc. */
    static final int MAX_TURNS = 6;

    /**
     * `js_properties` key holding the dialogue prompt text — user-editable on {@code /cv} ("Knowledge
     * Bank AI Assistant — dialogue prompt"), falling back to {@code default-values.yml}'s
     * {@code kb_dialogue_prompt} ({@link DefaultValuesConfig#getKbDialoguePrompt()}) when unset or
     * blank. Only the text is configurable — see the class javadoc on the fixed two-JSON-shape
     * contract {@link #parseTurn} enforces.
     */
    public static final String PROMPT_KEY = "kb_dialogue_prompt";

    /**
     * `js_properties` key for the post-training reinforcement-quiz prompt — user-editable on
     * {@code /cv} alongside {@link #PROMPT_KEY}, falling back to {@code default-values.yml}'s
     * {@code kb_quiz_prompt} ({@link DefaultValuesConfig#getKbQuizPrompt()}). Unlike {@link #PROMPT_KEY},
     * this text is never consumed by this service directly — the quiz itself only ever runs on-device
     * (Android's {@code GeminiDialogueEngine}, against the {@code LEARNT} queue); the backend's only
     * role is storing the admin-edited text and mirroring it down on sync (see
     * {@code SyncService#currentKbQuizPrompt}).
     */
    public static final String QUIZ_PROMPT_KEY = "kb_quiz_prompt";

    /** Per-request-type model override for KB dialogue turns — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "kb_dialogue_model_override";

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final RateLimiterService rateLimiterService;
    private final KnowledgeBankManager knowledgeBankManager;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public KnowledgeBankDialogueService(RateLimiterService rateLimiterService,
                                        KnowledgeBankManager knowledgeBankManager,
                                        JsPropertyManager jsPropertyManager,
                                        ModelOverrideManager modelOverrideManager,
                                        DefaultValuesConfig defaultValuesConfig) {
        this.rateLimiterService = rateLimiterService;
        this.knowledgeBankManager = knowledgeBankManager;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.defaultValuesConfig = defaultValuesConfig;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.KB_DIALOGUE, this::runTurn);
    }

    /** The fixed per-entry dedup id — mirrors {@code CvMatchService.enqueue}'s jobId-as-id idiom, not {@code CandidateProjectService}'s (found to have a broken dedup check for omitting jobId from its payload). */
    private static String queueId(Long entryId) {
        return "kb-dialogue-" + entryId;
    }

    public boolean isTurnQueued(Long entryId) {
        return rateLimiterService.isJobQueued(queueId(entryId), RateLimiterService.RequestType.KB_DIALOGUE);
    }

    /**
     * Enqueues one dialogue turn — the very first call for an entry (no {@code answer}, not
     * {@code skipped}) kicks the dialogue off; every subsequent call carries the candidate's reply
     * to the previous question. Durable/async like every other LLM call in the app — the caller
     * polls {@link RateLimiterService#pollResult}.
     */
    public String enqueueTurn(Long entryId, String answer, boolean skipped) {
        String id = queueId(entryId);
        Map<String, String> payload = new HashMap<>();
        payload.put("jobId", id);
        payload.put("entryId", String.valueOf(entryId));
        if (answer != null) payload.put("answer", answer);
        payload.put("skipped", String.valueOf(skipped));
        payload.put("source", "webapp:KnowledgeBankDialogueService#enqueueTurn (Knowledge Bank interactive Q&A dialogue)");
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.KB_DIALOGUE, id, payload);
    }

    private Map<String, Object> runTurn(Map<String, String> payload) throws Exception {
        Long entryId = Long.valueOf(payload.get("entryId"));
        KnowledgeBankEntry entry = knowledgeBankManager.findById(entryId)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + entryId));

        boolean skipped = Boolean.parseBoolean(payload.getOrDefault("skipped", "false"));
        String answer = payload.get("answer");
        log.info("KB dialogue: incoming turn for entry {} (answer={}, skipped={})", entryId,
                answer == null ? "<none>" : "\"" + answer + "\"", skipped);
        // A reply turn carries an answer or a skip; the very first call (starting the dialogue) carries neither.
        if (answer != null || skipped) {
            String text = skipped ? "[SKIPPED — could not answer]" : answer;
            entry = knowledgeBankManager.appendTranscriptTurn(entryId, "user", text, skipped);
        }

        int questionsSoFar = countBotTurns(entry.getDialogueTranscript());
        log.info("KB dialogue: entry {} transcript so far ({} bot question(s) asked):\n{}", entryId, questionsSoFar, entry.getDialogueTranscript());
        if (questionsSoFar >= MAX_TURNS) {
            String summary = fallbackSummary(entry);
            log.info("KB dialogue: hard cap ({}) reached for entry {}, finalizing deterministically without a further LLM call. Summary: \"{}\"", MAX_TURNS, entryId, summary);
            return Map.of("entryId", entryId, "summary", summary);
        }

        java.util.List<ConversationTurn> turns = buildTurns(entry, questionsSoFar);
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String preferredModel = payload.getOrDefault("llmModel", "");
        log.info("KB dialogue: LLM request for entry {} ({} turns, provider={}, model={}):\n{}",
                entryId, turns.size(), engine.getProviderId(), preferredModel.isEmpty() ? "<default>" : preferredModel, describeTurns(turns));
        String response = engine.submitFrom(turns, preferredModel);
        log.info("KB dialogue: LLM response for entry {} ({} chars):\n{}", entryId, response.length(), response);

        Turn turn = parseTurn(stripCodeFence(response));
        if (turn == null) {
            // Unparseable reply — degrade to a deterministic finalize rather than leaving the candidate stuck.
            log.warn("KB dialogue: unparseable reply for entry {}, finalizing from transcript instead", entryId);
            return Map.of("entryId", entryId, "summary", fallbackSummary(entry));
        }
        log.info("KB dialogue: parsed reply for entry {} -> stage={}, text=\"{}\"", entryId, turn.stage, turn.text);
        if ("question".equals(turn.stage)) {
            java.util.List<String> priorQuestions = priorBotQuestions(entry.getDialogueTranscript());
            if (isDuplicateQuestion(turn.text, priorQuestions)) {
                log.warn("KB dialogue: LLM repeated a prior question verbatim for entry {} (\"{}\"); prior questions were {}; retrying once with an explicit correction",
                        entryId, turn.text, priorQuestions);
                // Append the rejected reply as an actual model turn, then correct it as a real user
                // turn — keeps the retry inside the same native conversation instead of a text patch.
                java.util.List<ConversationTurn> retryTurns = new java.util.ArrayList<>(turns);
                retryTurns.add(ConversationTurn.model(stripCodeFence(response)));
                retryTurns.add(ConversationTurn.user("Your previous reply repeated a question you already asked verbatim: \"" + turn.text
                        + "\". That is not allowed — pick a different, unexplored angle (with its own example hint), or respond with the \"sufficient\" shape if no more angles remain."));
                String retryResponse = engine.submitFrom(retryTurns, preferredModel);
                log.info("KB dialogue: retry LLM response for entry {} ({} chars):\n{}", entryId, retryResponse.length(), retryResponse);
                Turn retryTurn = parseTurn(stripCodeFence(retryResponse));
                boolean stillStuck = retryTurn == null
                        || ("question".equals(retryTurn.stage) && isDuplicateQuestion(retryTurn.text, priorQuestions));
                if (stillStuck) {
                    log.warn("KB dialogue: retry still repeated/unparseable for entry {}, finalizing deterministically instead of resurfacing the same question", entryId);
                    return Map.of("entryId", entryId, "summary", fallbackSummary(entry));
                }
                turn = retryTurn;
            }
        }
        if ("sufficient".equals(turn.stage)) {
            knowledgeBankManager.appendTranscriptTurn(entryId, "bot", turn.text, false);
            log.info("KB dialogue: entry {} finalized by the model. Summary: \"{}\"", entryId, turn.text);
            return Map.of("entryId", entryId, "summary", turn.text);
        }
        knowledgeBankManager.appendTranscriptTurn(entryId, "bot", turn.text, false);
        knowledgeBankManager.markInProgress(entryId);
        log.info("KB dialogue: entry {} asking question {}/{}: \"{}\"", entryId, questionsSoFar + 1, MAX_TURNS, turn.text);
        Map<String, Object> result = new HashMap<>();
        result.put("entryId", entryId);
        result.put("question", turn.text);
        result.put(RateLimiterService.NEEDS_INPUT_SENTINEL_KEY, true);
        return result;
    }

    /** Compact one-line-per-turn dump of a {@link ConversationTurn} list for request logging — full text, not just a count, so a looping dialogue can be diagnosed from the logs alone. */
    private String describeTurns(java.util.List<ConversationTurn> turns) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < turns.size(); i++) {
            ConversationTurn t = turns.get(i);
            sb.append("  [").append(i).append("] ").append(t.role()).append(": ").append(t.text()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Builds the engine's native {@code List<ConversationTurn>} instead of flattening the transcript
     * into one text blob — the instruction/context goes in the first {@code USER} turn, then every
     * later transcript turn is replayed with its real {@code MODEL}/{@code USER} role (a bot question
     * re-serialized to the same {@code {"stage":"question",...}} shape the model actually produced it
     * in). A provider with a native multi-turn representation (Gemini) sees its own prior replies as
     * genuine {@code model}-role turns — a stronger repeat-guard than asking it to parse "already
     * asked" out of a text description, since role separation is unambiguous where free-text labels
     * can be missed or reinterpreted; a provider without one (Ollama) flattens this same list itself
     * (see {@link LLMAbstractEngine#flattenTurns}).
     */
    private java.util.List<ConversationTurn> buildTurns(KnowledgeBankEntry entry, int turnNumber) {
        String dialoguePrompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getKbDialoguePrompt());
        String instruction = dialoguePrompt
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nThis is turn " + (turnNumber + 1) + " of at most " + MAX_TURNS + " questions."
                + "\n\nPROJECT: " + nullSafe(entry.getProject())
                + "\nSKILL: " + nullSafe(entry.getSkill())
                + "\nCANDIDATE'S ORIGINAL NOTE: " + nullSafe(entry.getDescription())
                + "\n\nVACANCY:\n" + PromptSafety.wrapUntrusted(entry.getVacancyText())
                + "\n\nThe conversation with the candidate follows as separate turns below, including your own prior replies verbatim. Never repeat a question you already asked, even rephrased — pick a different, unexplored angle, or respond with the \"sufficient\" shape once no more angles remain.";
        java.util.List<ConversationTurn> turns = new java.util.ArrayList<>();
        turns.add(ConversationTurn.user(instruction));
        turns.addAll(replayTranscriptTurns(entry.getDialogueTranscript()));
        return turns;
    }

    private java.util.List<ConversationTurn> replayTranscriptTurns(String json) {
        java.util.List<ConversationTurn> turns = new java.util.ArrayList<>();
        if (json == null || json.isBlank()) return turns;
        try {
            JsonNode arr = objectMapper.readTree(json);
            if (!arr.isArray()) return turns;
            for (JsonNode n : arr) {
                String text = n.path("text").asText("");
                turns.add("bot".equals(n.path("role").asText())
                        ? ConversationTurn.model(botTurnJson(text))
                        : ConversationTurn.user(text));
            }
        } catch (Exception ignored) {
            // Empty replay — treated as "no prior turns", the safe default.
        }
        return turns;
    }

    /** Re-serializes a stored bot question back into the {@code {"stage":"question",...}} shape it was originally produced in, so the replayed {@code model} turn matches what the model actually said. */
    private String botTurnJson(String question) {
        return objectMapper.createObjectNode().put("stage", "question").put("question", question).toString();
    }

    /** All prior bot question texts, in order — used by {@link #isDuplicateQuestion} to catch an LLM repeating itself verbatim. */
    private java.util.List<String> priorBotQuestions(String json) {
        java.util.List<String> questions = new java.util.ArrayList<>();
        if (json == null || json.isBlank()) return questions;
        try {
            JsonNode arr = objectMapper.readTree(json);
            if (!arr.isArray()) return questions;
            for (JsonNode n : arr) {
                if ("bot".equals(n.path("role").asText())) {
                    questions.add(n.path("text").asText(""));
                }
            }
        } catch (Exception ignored) {
            // Empty list — treated as "no prior questions", the safe default.
        }
        return questions;
    }

    /** Case/whitespace-insensitive equality against any prior bot question — good enough to catch the verbatim-repeat failure mode this guards against. */
    private boolean isDuplicateQuestion(String question, java.util.List<String> priorQuestions) {
        String normalized = normalize(question);
        for (String prior : priorQuestions) {
            if (normalized.equals(normalize(prior))) return true;
        }
        return false;
    }

    private String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase().replaceAll("\\s+", " ");
    }

    private int countBotTurns(String json) {
        if (json == null || json.isBlank()) return 0;
        try {
            JsonNode arr = objectMapper.readTree(json);
            if (!arr.isArray()) return 0;
            int count = 0;
            for (JsonNode n : arr) {
                if ("bot".equals(n.path("role").asText())) count++;
            }
            return count;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Deterministic finalize with no further LLM call — used when the hard cap is hit or the model's reply can't be parsed. */
    private String fallbackSummary(KnowledgeBankEntry entry) {
        StringBuilder sb = new StringBuilder(nullSafe(entry.getDescription()));
        if (entry.getDialogueTranscript() != null && !entry.getDialogueTranscript().isBlank()) {
            try {
                JsonNode arr = objectMapper.readTree(entry.getDialogueTranscript());
                if (arr.isArray()) {
                    for (JsonNode n : arr) {
                        if ("user".equals(n.path("role").asText()) && !n.path("skipped").asBoolean(false)) {
                            sb.append(" ").append(n.path("text").asText(""));
                        }
                    }
                }
            } catch (Exception ignored) {
                // Keep the description-only fallback.
            }
        }
        return sb.toString().trim();
    }

    private record Turn(String stage, String text) {}

    private Turn parseTurn(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            String stage = root.path("stage").asText("");
            if ("question".equals(stage)) {
                String question = root.path("question").asText("");
                return question.isBlank() ? null : new Turn("question", question);
            }
            if ("sufficient".equals(stage)) {
                String summary = root.path("summary").asText("");
                return summary.isBlank() ? null : new Turn("sufficient", summary);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
