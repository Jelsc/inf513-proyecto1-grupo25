package local.inf513.email.outbound;

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Date;
import java.util.HexFormat;
import java.util.Properties;

public final class SmtpEmailDeliveryTransport implements EmailDeliveryTransport {
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String from;
    private final boolean startTls;
    private final boolean ssl;
    private final int timeoutMillis;
    private final Path storageRoot;

    public SmtpEmailDeliveryTransport(String host, int port, String username, String password, String from,
                                      boolean startTls, boolean ssl, int timeoutMillis) {
        this(host, port, username, password, from, startTls, ssl, timeoutMillis,
                Path.of("/var/lib/p1/private/academic"));
    }

    public SmtpEmailDeliveryTransport(String host, int port, String username, String password, String from,
                                      boolean startTls, boolean ssl, int timeoutMillis, Path storageRoot) {
        if (host == null || host.isBlank() || port < 1 || port > 65535 || timeoutMillis < 1
                || (ssl && startTls) || from == null || from.isBlank()
                || ((username == null || username.isBlank()) != (password == null || password.isEmpty()))) {
            throw new IllegalArgumentException("Invalid SMTP configuration");
        }
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.from = from;
        this.startTls = startTls;
        this.ssl = ssl;
        this.timeoutMillis = timeoutMillis;
        this.storageRoot = storageRoot.toAbsolutePath().normalize();
    }

    @Override
    public void deliver(Connection connection, String outboxId, String messageId,
                        String recipient, String body) throws Exception {
        Properties properties = new Properties();
        properties.setProperty("mail.smtp.host", host);
        properties.setProperty("mail.smtp.port", Integer.toString(port));
        properties.setProperty("mail.smtp.auth", Boolean.toString(username != null && !username.isBlank()));
        if (!ssl && !startTls) {
            // Never fall back to cleartext password mechanisms on an unencrypted connection.
            properties.setProperty("mail.smtp.sasl.enable", "true");
            properties.setProperty("mail.smtp.sasl.mechanisms", "CRAM-MD5");
            properties.setProperty("mail.smtp.auth.mechanisms", "CRAM-MD5");
        }
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(startTls));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(startTls));
        properties.setProperty("mail.smtp.ssl.enable", Boolean.toString(ssl));
        properties.setProperty("mail.smtp.connectiontimeout", Integer.toString(timeoutMillis));
        properties.setProperty("mail.smtp.timeout", Integer.toString(timeoutMillis));
        properties.setProperty("mail.smtp.writetimeout", Integer.toString(timeoutMillis));
        Session session = Session.getInstance(properties);
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from, true));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
        message.setSubject("P1 email command reply", "UTF-8");
        OutboxAttachment attachment = readAuthorizedAttachment(connection, outboxId);
        message.setContent(buildReplyContent(body, attachment));
        // Stable across retries: a timeout can mean accepted by the remote server.
        message.setHeader("Message-ID", "<" + outboxId + "@p1.invalid>");
        message.setHeader("X-P1-Command-Message-ID", messageId);
        message.setSentDate(new Date());
        if (username == null || username.isBlank()) {
            Transport.send(message);
        } else {
            Transport.send(message, username, password);
        }
    }

    public static MimeMultipart buildReplyContent(String body, String filename, String mimeType, byte[] bytes)
            throws jakarta.mail.MessagingException {
        return buildReplyContent(body, bytes == null ? null : new OutboxAttachment(filename, mimeType, bytes));
    }

    private static MimeMultipart buildReplyContent(String body, OutboxAttachment attachment)
            throws jakarta.mail.MessagingException {
        MimeBodyPart plain = new MimeBodyPart();
        plain.setText(body, "UTF-8");
        MimeBodyPart html = new MimeBodyPart();
        html.setText("<!doctype html><html><body style=\"margin:0;padding:24px;"
                + "font-family:Arial,Helvetica,sans-serif;color:#202124;line-height:1.5\">"
                + "<pre style=\"margin:0;white-space:pre-wrap;overflow-wrap:anywhere;font:inherit\">"
                + escapeHtml(body) + "</pre></body></html>", "UTF-8", "html");
        html.setHeader("Content-Type", "text/html; charset=UTF-8");
        MimeMultipart alternatives = new MimeMultipart("alternative");
        alternatives.addBodyPart(plain);
        alternatives.addBodyPart(html);
        if (attachment == null) return alternatives;

        MimeBodyPart bodyPart = new MimeBodyPart();
        bodyPart.setContent(alternatives);
        MimeBodyPart file = new MimeBodyPart();
        file.setDataHandler(new jakarta.activation.DataHandler(
                new ByteArrayDataSource(attachment.bytes(), attachment.mimeType())));
        file.setFileName(attachment.filename());
        MimeMultipart mixed = new MimeMultipart("mixed");
        mixed.addBodyPart(bodyPart);
        mixed.addBodyPart(file);
        return mixed;
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private OutboxAttachment readAuthorizedAttachment(Connection c, String outboxId) throws Exception {
        try (PreparedStatement query = c.prepareStatement("""
                SELECT a.filename,a.mime_type,a.size_bytes,a.sha256,f.disk,f.path,
                       p.status,p.published_at,f.is_active,f.is_primary
                FROM email_outbox_attachments a
                JOIN academic_product_files f ON f.id=a.academic_product_file_id
                JOIN academic_products p ON p.id=f.academic_product_id
                WHERE a.outbox_id=? FOR SHARE OF p,f
                """)) {
            query.setObject(1, java.util.UUID.fromString(outboxId));
            try (ResultSet r = query.executeQuery()) {
                if (!r.next()) return null;
                if (!"published".equals(r.getString("status")) || r.getTimestamp("published_at") == null
                        || !r.getBoolean("is_active") || !r.getBoolean("is_primary")
                        || !"academic_private".equals(r.getString("disk"))) {
                    throw new SQLException("attachment is no longer authorized");
                }
                String key = r.getString("path");
                if (key == null || !key.matches("products/[1-9][0-9]*/[0-9a-fA-F-]{36}\\.(pdf|doc|docx)")
                        && !key.matches("email-imports/[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}\\.(pdf|doc|docx)")) {
                    throw new SQLException("attachment key is invalid");
                }
                Path file = storageRoot.resolve(key).normalize();
                if (!file.startsWith(storageRoot)) throw new SQLException("attachment key is invalid");
                long expectedSize = r.getLong("size_bytes");
                if (expectedSize < 1 || expectedSize > 5L * 1024 * 1024 || Files.size(file) != expectedSize) {
                    throw new SQLException("attachment size is invalid");
                }
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length != r.getLong("size_bytes")
                        || !MessageDigest.isEqual(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(bytes)).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        r.getString("sha256").getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                    throw new SQLException("attachment integrity check failed");
                }
                return new OutboxAttachment(r.getString("filename"), r.getString("mime_type"), bytes);
            }
        }
    }

    private record OutboxAttachment(String filename, String mimeType, byte[] bytes) {}
}
