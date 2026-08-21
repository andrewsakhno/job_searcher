package com.jobsearcher.model;

/** Lifecycle of a {@link LinkedinChatMessage} authored by the candidate's side ("me") — see {@link LinkedinChatMessage#getStatus()}. */
public enum LinkedinMessageStatus {
    /** Drafted by the model, inserted into {@code linkedin_chat_messages} the instant it's ready — not yet actually sent on LinkedIn. */
    DRAFT,
    /** Actually sent — either confirmed the moment the extension reports {@code mark-sent}, or (for rows scraped straight off the page, e.g. "them" messages) true from creation. */
    SEND
}
