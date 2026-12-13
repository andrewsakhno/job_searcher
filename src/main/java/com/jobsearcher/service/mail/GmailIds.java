package com.jobsearcher.service.mail;

/**
 * Converts Gmail's numeric IMAP ids ({@code X-GM-MSGID} / {@code X-GM-THRID}) to and from the lowercase hex
 * strings the Gmail web/REST API uses. The hex form is what {@code gmail_inbox_message}, {@code gmail_seen_message}
 * and {@code sent_email} already store, so it must stay byte-identical (no padding, lowercase).
 */
public final class GmailIds {

    private static final int HEX_RADIX = 16;

    private GmailIds() {}

    public static String toHex(long id) {
        return Long.toHexString(id);
    }

    public static long fromHex(String hex) {
        return Long.parseUnsignedLong(hex.trim(), HEX_RADIX);
    }
}
