package com.jobsearcher.service.email;

/** Gmail's hex identifiers of a sent message; {@code threadId} may be null when Gmail has not indexed it yet. */
public record SentMessage(String id, String threadId) {}
