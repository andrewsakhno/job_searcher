package com.jobsearcher.model;

/** Why a request landed in the external queue. */
public enum ExternalLlmOrigin {
    /** The configured provider was unavailable (cooldown, quota, no model). */
    AUTO_FALLBACK,
    /** External mode was forced on for this request type. */
    FORCED_MODE
}
