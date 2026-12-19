package local.inf513.email.inbound;

import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.util.Properties;

/** Read-only POP3/POP3S mailbox adapter. It never sets DELETED or expunges. */
public final class Pop3MailboxSource implements MailboxSource {
    private static final int MAX_RAW_BYTES = Rfc822EmailAdapter.MAX_RAW_BYTES;
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final boolean ssl;
    private final boolean startTls;
    private final int timeoutMillis;

    public Pop3MailboxSource(String host, int port, String username, String password,
                             boolean ssl, boolean startTls, int timeoutMillis) {
        if (host == null || host.isBlank() || port < 1 || port > 65535
                || username == null || username.isBlank() || password == null || password.isBlank()
                || (ssl && startTls) || timeoutMillis < 100 || timeoutMillis > 120_000) {
            throw new IllegalArgumentException("Invalid POP3 configuration");
        }
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.ssl = ssl;
        this.startTls = startTls;
        this.timeoutMillis = timeoutMillis;
    }

    @Override
    public void poll(ProcessedMailboxUids processed, int maximumNewMessages,
                     MailboxHandler handler) throws Exception {
        String protocol = ssl ? "pop3s" : "pop3";
        Properties properties = new Properties();
        properties.setProperty("mail." + protocol + ".connectiontimeout", Integer.toString(timeoutMillis));
        properties.setProperty("mail." + protocol + ".timeout", Integer.toString(timeoutMillis));
        properties.setProperty("mail." + protocol + ".writetimeout", Integer.toString(timeoutMillis));
        properties.setProperty("mail." + protocol + ".ssl.checkserveridentity", "true");
        if (startTls) {
            properties.setProperty("mail.pop3.starttls.enable", "true");
            properties.setProperty("mail.pop3.starttls.required", "true");
        }
        Session session = Session.getInstance(properties);
        Store store = session.getStore(protocol);
        try {
            store.connect(host, port, username, password);
            Folder inbox = store.getFolder("INBOX");
            try {
                inbox.open(Folder.READ_ONLY);
                Message[] messages = inbox.getMessages();
                FetchProfile fetch = new FetchProfile();
                fetch.add(UIDFolder.FetchProfileItem.UID);
                fetch.add(FetchProfile.Item.ENVELOPE);
                inbox.fetch(messages, fetch);
                int newMessages = 0;
                for (Message message : messages) {
                    String uid = readUid(message);
                    if (processed.contains(uid)) continue;
                    if (newMessages >= maximumNewMessages) break;
                    newMessages++;
                    int size = message.getSize();
                    if (size > MAX_RAW_BYTES) {
                        handler.accept(new MailboxMessage(uid, null, "message_size"));
                        continue;
                    }
                    try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        message.writeTo(new BoundedOutputStream(bytes, MAX_RAW_BYTES));
                        handler.accept(new MailboxMessage(uid, bytes.toByteArray(), null));
                    } catch (MessageTooLargeException exception) {
                        handler.accept(new MailboxMessage(uid, null, "message_size"));
                    }
                }
            } finally {
                if (inbox.isOpen()) inbox.close(false);
            }
        } finally {
            if (store.isConnected()) store.close();
        }
    }

    private String readUid(Message message) throws MessagingException {
        try {
            // UIDL is provider-specific; fail closed if the POP server/provider cannot supply it.
            Object value = message.getFolder().getClass()
                    .getMethod("getUID", Message.class).invoke(message.getFolder(), message);
            if (!(value instanceof String uid) || uid.isBlank() || uid.length() > 512
                    || uid.codePoints().anyMatch(Character::isISOControl)) {
                throw new MessagingException("POP3 server returned an invalid UIDL");
            }
            return uid;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException exception) {
            throw new MessagingException("POP3 UIDL support is required", exception);
        }
    }

    private static final class BoundedOutputStream extends FilterOutputStream {
        private final int maximum;
        private int written;

        BoundedOutputStream(OutputStream output, int maximum) {
            super(output);
            this.maximum = maximum;
        }

        @Override
        public void write(int value) throws IOException {
            if (written >= maximum) throw new MessageTooLargeException();
            out.write(value);
            written++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if ((long) written + length > maximum) throw new MessageTooLargeException();
            out.write(bytes, offset, length);
            written += length;
        }
    }

    private static final class MessageTooLargeException extends IOException {}
}
