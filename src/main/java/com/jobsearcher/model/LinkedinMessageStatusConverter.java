package com.jobsearcher.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tolerant reader for {@code linkedin_chat_messages.status}. Rows written outside the entity (legacy
 * values {@code APPROVED}/{@code SENT}) would otherwise make Hibernate throw "No enum constant" and
 * break the whole conversation read. APPROVED = not yet dispatched -> DRAFT; SENT -> SEND.
 */
@Converter
public class LinkedinMessageStatusConverter implements AttributeConverter<LinkedinMessageStatus, String> {

    private static final Logger log = LoggerFactory.getLogger(LinkedinMessageStatusConverter.class);

    @Override
    public String convertToDatabaseColumn(LinkedinMessageStatus attribute) {
        return (attribute == null ? LinkedinMessageStatus.SEND : attribute).name();
    }

    @Override
    public LinkedinMessageStatus convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank()) return LinkedinMessageStatus.SEND;
        switch (dbData.trim().toUpperCase()) {
            case "DRAFT":
            case "APPROVED":
                return LinkedinMessageStatus.DRAFT;
            case "SEND":
            case "SENT":
                return LinkedinMessageStatus.SEND;
            default:
                log.warn("Unknown LinkedinMessageStatus in DB: '{}', treating as SEND", dbData);
                return LinkedinMessageStatus.SEND;
        }
    }
}
