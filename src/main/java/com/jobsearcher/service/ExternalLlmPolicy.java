package com.jobsearcher.service;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService.RequestType;
import com.jobsearcher.service.llm.ExternalLlmContext;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Decides, per request type, whether an LLM request may be answered by an external model. Kept apart
 * from {@code ExternalLlmService} (which needs {@link RateLimiterService} for replay) so the rate
 * limiter can consult it without a dependency cycle. Settings are `js_properties`, applied immediately.
 */
@Component
public class ExternalLlmPolicy {

    public static final String MODE_KEY = "external_llm_mode";
    public static final String TYPES_KEY = "external_llm_types";

    public enum ExternalMode {
        /** Never use the external queue; failures behave as before. */
        OFF,
        /** Try the configured provider; park the request only when it is unavailable. */
        FALLBACK,
        /** Park every request of an eligible type without calling a provider. */
        ALWAYS
    }

    /** Batch types that tolerate hours of latency. Interactive/latency-sensitive types are never eligible. */
    public static final Set<RequestType> DEFAULT_TYPES = Set.of(
            RequestType.CV_GENERATE, RequestType.COVER_LETTER_GENERATE, RequestType.CV_MATCH,
            RequestType.VACANCY_DEVIATION, RequestType.SUMMARIZE_FB_POST, RequestType.RELEVANCE_FB_POST,
            RequestType.SKILL_EXTRACT);

    private static final Set<RequestType> NEVER_ELIGIBLE = Set.of(
            RequestType.KB_DIALOGUE, RequestType.LINKEDIN_CHAT_REPLY, RequestType.LINKEDIN_CHAT_REPLY_REPHRASE,
            RequestType.BROWSER_AGENT_STEP, RequestType.VERIFY_KEY, RequestType.TRANSLATE);

    private final JsPropertyManager jsPropertyManager;

    public ExternalLlmPolicy(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    public ExternalMode getMode() {
        return jsPropertyManager.findById(MODE_KEY)
                .map(JsProperty::getValue)
                .map(v -> {
                    try {
                        return ExternalMode.valueOf(v.trim().toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        return ExternalMode.FALLBACK;
                    }
                })
                .orElse(ExternalMode.FALLBACK);
    }

    public Set<RequestType> getEligibleTypes() {
        Optional<String> configured = jsPropertyManager.findById(TYPES_KEY)
                .map(JsProperty::getValue).filter(v -> !v.isBlank());
        if (configured.isEmpty()) return DEFAULT_TYPES;
        Set<RequestType> types = EnumSet.noneOf(RequestType.class);
        Arrays.stream(configured.get().split(","))
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .forEach(name -> {
                    try {
                        types.add(RequestType.valueOf(name));
                    } catch (IllegalArgumentException ignored) {
                        // Unknown names in the property are skipped, not fatal.
                    }
                });
        types.removeAll(NEVER_ELIGIBLE);
        return types;
    }

    /** The engine context mode for a request of this type, or empty when it must run on the provider as usual. */
    public Optional<ExternalLlmContext.Mode> contextModeFor(RequestType type) {
        ExternalMode mode = getMode();
        if (mode == ExternalMode.OFF || !getEligibleTypes().contains(type)) return Optional.empty();
        return Optional.of(mode == ExternalMode.ALWAYS
                ? ExternalLlmContext.Mode.DEFER_ALWAYS
                : ExternalLlmContext.Mode.DEFER_ON_UNAVAILABLE);
    }
}
