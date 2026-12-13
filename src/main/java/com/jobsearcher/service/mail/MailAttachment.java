package com.jobsearcher.service.mail;

/** Metadata of one MIME attachment (bytes are never downloaded). {@code sizeBytes} is -1 when the server did not report it. */
public record MailAttachment(String fileName, String mimeType, int sizeBytes) {}
