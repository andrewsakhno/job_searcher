package com.jobsearcher.service.llm;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Per-thread switch consulted by {@link LLMAbstractEngine} on every call. While active, the engine
 * first replays supplied external responses in order (see {@link #nextResponse}); once those run out
 * it either defers the call ({@link ExternalLlmDeferredException}) or, in
 * {@link Mode#DEFER_ON_UNAVAILABLE}, tries the real model first and defers only if it is unavailable.
 */
public final class ExternalLlmContext {

    public enum Mode {
        /** Never call a model: every call not covered by a supplied response is deferred. */
        DEFER_ALWAYS,
        /** Call the model normally; defer only when the provider is unavailable. */
        DEFER_ON_UNAVAILABLE,
        /** Replaying a submitted result: supplied responses only, the next unanswered call is deferred. */
        REPLAY
    }

    private static final ThreadLocal<ExternalLlmContext> CURRENT = new ThreadLocal<>();

    private final Mode mode;
    private final Deque<String> responses;

    private ExternalLlmContext(Mode mode, List<String> responses) {
        this.mode = mode;
        this.responses = new ArrayDeque<>(responses);
    }

    public static ExternalLlmContext current() { return CURRENT.get(); }

    /** Installs a context for the current thread; always pair with {@link #clear()} in a finally block. */
    public static void install(Mode mode, List<String> responses) {
        CURRENT.set(new ExternalLlmContext(mode, responses));
    }

    public static void clear() { CURRENT.remove(); }

    public Mode getMode() { return mode; }

    /** The next supplied response, consumed in the order the original calls were made. */
    public Optional<String> nextResponse() { return Optional.ofNullable(responses.pollFirst()); }
}
