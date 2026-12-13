package com.jobsearcher.service.mail;

import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.model.UserGmailCredentials;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.StoreClosedException;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Owns the single long-lived Gmail IMAP connection (SRP: connection lifecycle + special-folder resolution).
 * Gmail caps concurrent IMAP connections per account and drops idle ones, so every caller shares one
 * {@link Store}; access is serialized and a dropped connection is reopened once transparently.
 *
 * <p>Folders are opened {@code READ_ONLY} and the store uses {@code peek=true}, so reading a message never
 * marks it as read. Special folders are located by their IMAP attribute ({@code \All}, {@code \Sent}),
 * never by name — Gmail localizes those names (e.g. {@code [Gmail]/Вся почта}).
 */
@Component
public class GmailImapConnection {

    private static final Logger log = LoggerFactory.getLogger(GmailImapConnection.class);

    static final String PROTOCOL = "gimaps";
    static final String HOST = "imap.gmail.com";
    static final int PORT = 993;
    private static final String PROP_PREFIX = "mail." + PROTOCOL + ".";
    private static final String ALL_FOLDERS_PATTERN = "*";

    /** Gmail special-use folders this app reads, keyed by their RFC 6154 attribute. */
    public enum Mailbox {
        ALL_MAIL("\\All"),
        SENT("\\Sent");

        private final String attribute;

        Mailbox(String attribute) {
            this.attribute = attribute;
        }
    }

    /** Work done against one open folder while the connection lock is held. */
    @FunctionalInterface
    public interface FolderWork<T> {
        T apply(IMAPFolder folder) throws MessagingException;
    }

    private final UserGmailCredentialsManager credentialsManager;
    private final int timeoutMillis;

    private Store store;
    private String connectedAs;
    private final Map<Mailbox, IMAPFolder> folders = new EnumMap<>(Mailbox.class);

    public GmailImapConnection(UserGmailCredentialsManager credentialsManager,
                               @Value("${email.gmail.timeout-millis:30000}") int timeoutMillis) {
        this.credentialsManager = credentialsManager;
        this.timeoutMillis = timeoutMillis;
    }

    /** Runs {@code work} against {@code mailbox} of {@code userId}'s account, reconnecting once if Gmail dropped the connection. */
    public synchronized <T> T withFolder(Long userId, Mailbox mailbox, FolderWork<T> work) throws MessagingException {
        UserGmailCredentials credentials = credentialsManager.findComplete(userId)
                .orElseThrow(() -> new IllegalStateException("Gmail is not connected: save the address and app password first"));
        try {
            return work.apply(openFolder(credentials, mailbox));
        } catch (FolderClosedException | StoreClosedException e) {
            log.info("Gmail IMAP: connection dropped ({}), reconnecting", e.getMessage());
            disconnect();
            return work.apply(openFolder(credentials, mailbox));
        }
    }

    /** Opens and immediately closes a throwaway connection: fails fast on a wrong address/app password. */
    public void verifyLogin(String email, String appPassword) throws MessagingException {
        Store probe = newSession().getStore(PROTOCOL);
        probe.connect(HOST, PORT, email, appPassword);
        probe.close();
    }

    @PreDestroy
    public synchronized void disconnect() {
        folders.values().forEach(GmailImapConnection::closeQuietly);
        folders.clear();
        if (store != null) {
            try {
                store.close();
            } catch (MessagingException e) {
                log.debug("Gmail IMAP: store close failed: {}", e.getMessage());
            }
        }
        store = null;
        connectedAs = null;
    }

    private IMAPFolder openFolder(UserGmailCredentials credentials, Mailbox mailbox) throws MessagingException {
        ensureStore(credentials);
        IMAPFolder folder = folders.get(mailbox);
        if (folder == null) {
            folder = findByAttribute(mailbox);
            folders.put(mailbox, folder);
        }
        if (!folder.isOpen()) folder.open(Folder.READ_ONLY);
        return folder;
    }

    private void ensureStore(UserGmailCredentials credentials) throws MessagingException {
        String identity = credentials.getUserId() + ":" + credentials.getEmail() + ":" + credentials.getAppPassword().hashCode();
        if (store != null && store.isConnected() && Objects.equals(identity, connectedAs)) return;
        disconnect();
        Store fresh = newSession().getStore(PROTOCOL);
        fresh.connect(HOST, PORT, credentials.getEmail(), credentials.getAppPassword());
        store = fresh;
        connectedAs = identity;
        log.info("Gmail IMAP: connected as {}", credentials.getEmail());
    }

    private IMAPFolder findByAttribute(Mailbox mailbox) throws MessagingException {
        for (Folder candidate : store.getDefaultFolder().list(ALL_FOLDERS_PATTERN)) {
            if (!(candidate instanceof IMAPFolder imap)) continue;
            for (String attribute : imap.getAttributes()) {
                if (mailbox.attribute.equalsIgnoreCase(attribute)) return imap;
            }
        }
        throw new MessagingException("Gmail folder with attribute " + mailbox.attribute
                + " not found (is it hidden from IMAP in Gmail settings?)");
    }

    private Session newSession() {
        Properties props = new Properties();
        props.put(PROP_PREFIX + "peek", "true");
        props.put(PROP_PREFIX + "connectiontimeout", String.valueOf(timeoutMillis));
        props.put(PROP_PREFIX + "timeout", String.valueOf(timeoutMillis));
        props.put(PROP_PREFIX + "writetimeout", String.valueOf(timeoutMillis));
        return Session.getInstance(props);
    }

    private static void closeQuietly(Folder folder) {
        try {
            if (folder.isOpen()) folder.close(false);
        } catch (MessagingException e) {
            log.debug("Gmail IMAP: folder close failed: {}", e.getMessage());
        }
    }
}
