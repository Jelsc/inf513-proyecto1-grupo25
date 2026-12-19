package local.inf513;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;

final class EmailPipeline {
    private static final int SENDER_HOURLY_LIMIT = 30;
    private static final int MAX_PENDING_OUTBOX = 1000;
    private static final int MAX_REPLY_BYTES = 20_000;

    private final PublicCommands.ConnectionFactory connections;
    private final EmailEnvelopeDecoder ingress;
    private final EnvelopeAuthenticator authenticator;
    private final CommandParser parser;
    private final CommandRouter commands;
    private final EmailDeliveryTransport delivery;
    private final PrivateAttachmentStore attachmentStore;

    EmailPipeline(PublicCommands.ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                  EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands) {
        this(connections, ingress, authenticator, parser, commands, new LocalEmailDeliveryTransport());
    }

    EmailPipeline(PublicCommands.ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                  EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands,
                  EmailDeliveryTransport delivery) {
        this(connections, ingress, authenticator, parser, commands, delivery, null);
    }

    EmailPipeline(PublicCommands.ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                  EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands,
                  EmailDeliveryTransport delivery, PrivateAttachmentStore attachmentStore) {
        this.connections = connections;
        this.ingress = ingress;
        this.authenticator = authenticator;
        this.parser = parser;
        this.commands = new CommandRouter(commands, connections);
        this.delivery = delivery;
        this.attachmentStore = attachmentStore;
    }

    IngestResult ingest(String rawEnvelope) {
        return ingest(rawEnvelope, false);
    }

    IngestResult ingest(String rawEnvelope, boolean signedMode) {
        String correlationId = UUID.randomUUID().toString();
        EmailEnvelopeDecoder.EmailEnvelope envelope;
        try {
            envelope = ingress.decode(rawEnvelope);
        } catch (EmailEnvelopeDecoder.EnvelopeException exception) {
            boolean persisted = recordRejected(correlationId, exception.reason(), null);
            return new IngestResult(correlationId, "rejected", persisted ? "rejected" : "unavailable");
        }

        List<String> storedKeys = new ArrayList<>();
        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                lockAdmission(connection);
                EnvelopeAuthenticator.Actor actor;
                try {
                    actor = authenticator.authenticate(envelope, signedMode, connection);
                } catch (EnvelopeAuthenticator.AuthenticationException exception) {
                    throw new Rejection(exception.reason());
                }
                String key = sha256(phpJson(List.of(signedMode, envelope.from(), envelope.to(), envelope.messageId())));
                String fingerprint = sha256(phpJson(List.of(
                        envelope.rawSubject(), envelope.body(), jsonValue(envelope.attachments()))));
                ExistingMessage existing = findByKey(connection, key);
                if (existing != null) {
                    if (!MessageDigest.isEqual(
                            existing.fingerprint().getBytes(StandardCharsets.US_ASCII),
                            fingerprint.getBytes(StandardCharsets.US_ASCII))) {
                        throw new Rejection("message_conflict");
                    }
                    audit(connection, existing.id(), "duplicate", null);
                    connection.commit();
                    return new IngestResult(existing.id(), "duplicate", existing.resultCode());
                }

                String nonceHash = actor == null ? null : actor.nonceHash();
                if (nonceHash != null && nonceAlreadyUsed(connection, nonceHash)) {
                    throw new Rejection("replay");
                }
                enforceAdmissionLimits(connection, envelope.from());
                String senderHash = sha256(envelope.from());
                insertMessage(connection, correlationId, key, fingerprint, senderHash, nonceHash,
                        actor == null ? null : actor.id());
                String command = null;
                String downloadCode = null;
                String status;
                String resultCode;
                String resultBody;
                Savepoint commandSavepoint = connection.setSavepoint();
                try {
                    CommandParser.ParsedCommand parsed = parser.parse(envelope.subject());
                    command = parsed.command();
                    if ("ARCHIVO_DESCARGAR".equals(command) && !parsed.parameters().isEmpty()) {
                        downloadCode = parsed.parameters().get(0);
                    }
                    JsonNode attachment = envelope.attachments().isEmpty() ? null : envelope.attachments().get(0);
                    if (attachment != null && !parsed.command().equals("ARCHIVO_SUBIR")) {
                        throw new CommandParser.CommandException("attachments");
                    }
                    resultBody = commands.execute(parsed, connection, actor, attachment,
                            signedMode, attachmentStore, storedKeys);
                    status = "completed";
                    resultCode = "ok";
                } catch (CommandParser.CommandException exception) {
                    connection.rollback(commandSavepoint);
                    storedKeys.forEach(attachmentStore == null ? storedKey -> {} : attachmentStore::delete);
                    resultBody = safeCommandError(exception.code());
                    status = "error";
                    resultCode = exception.code();
                } catch (SQLException exception) {
                    connection.rollback(commandSavepoint);
                    storedKeys.forEach(attachmentStore == null ? storedKey -> {} : attachmentStore::delete);
                    resultBody = "No se pudo procesar el comando. Contacte al administrador con el identificador de referencia.";
                    status = "error";
                    resultCode = "internal_error";
                    audit(connection, correlationId, resultCode, diagnostic(exception));
                } finally {
                    try {
                        connection.releaseSavepoint(commandSavepoint);
                    } catch (SQLException ignored) {
                        // Some drivers release savepoints automatically on rollback.
                    }
                }

                updateMessage(connection, correlationId, command, status, resultCode);
                String reply = ("completed".equals(status) ? "Éxito" : "Error")
                        + "\nReferencia: " + correlationId + "\n" + truncateUtf8(resultBody, MAX_REPLY_BYTES);
                UUID outboxId = UUID.randomUUID();
                insertOutbox(connection, outboxId.toString(), correlationId, envelope.from(), reply);
                if ("completed".equals(status) && "ARCHIVO_DESCARGAR".equals(command)) {
                    attachPublishedFile(connection, outboxId, downloadCode);
                }
                audit(connection, correlationId, resultCode, null);
                connection.commit();
                return new IngestResult(correlationId, status, resultCode);
            } catch (Rejection rejection) {
                connection.rollback();
                audit(connection, correlationId, rejection.reason(), null);
                connection.commit();
                return new IngestResult(correlationId, "rejected", "rejected");
            } catch (SQLException exception) {
                connection.rollback();
                storedKeys.forEach(attachmentStore == null ? keyValue -> {} : attachmentStore::delete);
                recordRejected(correlationId, "ingress_failure", exception);
                return new IngestResult(correlationId, "rejected", "unavailable");
            }
        } catch (SQLException exception) {
            storedKeys.forEach(attachmentStore == null ? keyValue -> {} : attachmentStore::delete);
            recordRejected(correlationId, "ingress_failure", exception);
            return new IngestResult(correlationId, "rejected", "unavailable");
        }
    }

    IngestResult rejectIngress(String reason) {
        String correlationId = UUID.randomUUID().toString();
        boolean persisted = recordRejected(correlationId, reason, null);
        return new IngestResult(correlationId, "rejected", persisted ? "rejected" : "unavailable");
    }

    int drain(int requestedLimit) throws SQLException {
        if (requestedLimit < 1 || requestedLimit > 100) {
            throw new IllegalArgumentException("limit");
        }
        int drained = 0;
        for (int i = 0; i < requestedLimit; i++) {
            boolean handled;
            try (Connection connection = connections.open()) {
                connection.setAutoCommit(false);
                try (PreparedStatement select = connection.prepareStatement("""
                        SELECT id, message_id, recipient, body, attempts FROM email_outbox
                        WHERE status = 'pending' AND available_at <= ?
                        ORDER BY created_at, id LIMIT 1 FOR UPDATE
                        """)) {
                    select.setTimestamp(1, nowTimestamp());
                    try (ResultSet row = select.executeQuery()) {
                        if (!row.next()) {
                            connection.commit();
                            break;
                        }
                        handled = true;
                        String outboxId = row.getString("id");
                        String messageId = row.getString("message_id");
                        int attempts = row.getInt("attempts") + 1;
                        Savepoint deliverySavepoint = connection.setSavepoint();
                        String status;
                        try {
                            delivery.deliver(connection, outboxId, messageId,
                                    row.getString("recipient"), row.getString("body"));
                            status = "delivered";
                        } catch (Exception exception) {
                            connection.rollback(deliverySavepoint);
                            status = attempts >= 5 ? "dead" : "pending";
                            audit(connection, messageId, "delivery_failed", diagnostic(exception));
                        }
                        LocalDateTime retryAt = now().plusSeconds(Math.min(3600, 30L * (1L << attempts)));
                        try (PreparedStatement update = connection.prepareStatement("""
                                UPDATE email_outbox SET attempts = ?, status = ?, available_at = ? WHERE id = ?
                                """)) {
                            update.setInt(1, attempts);
                            update.setString(2, status);
                            update.setTimestamp(3, Timestamp.valueOf(retryAt));
                            setUuid(update, 4, outboxId);
                            update.executeUpdate();
                        }
                        audit(connection, messageId, "outbox_" + status, null);
                        connection.commit();
                    }
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            }
            if (!handled) {
                break;
            }
            drained++;
        }
        return drained;
    }

    private void lockAdmission(Connection connection) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT id FROM email_admission WHERE id = 1 FOR UPDATE");
             ResultSet result = lock.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("admission row missing");
            }
        }
    }

    private ExistingMessage findByKey(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, fingerprint, result_code FROM email_messages WHERE envelope_key = ?")) {
            select.setString(1, key);
            try (ResultSet result = select.executeQuery()) {
                return result.next() ? new ExistingMessage(
                        result.getString("id"), result.getString("fingerprint"), result.getString("result_code")) : null;
            }
        }
    }

    private void enforceAdmissionLimits(Connection connection, String sender) throws SQLException, Rejection {
        String senderHash = sha256(sender);
        LocalDateTime hourStart = now().withMinute(0).withSecond(0).withNano(0);
        try (PreparedStatement count = connection.prepareStatement(
                "SELECT COUNT(*) FROM email_messages WHERE sender_hash = ? AND created_at >= ?")) {
            count.setString(1, senderHash);
            count.setTimestamp(2, Timestamp.valueOf(hourStart));
            try (ResultSet result = count.executeQuery()) {
                result.next();
                if (result.getInt(1) >= SENDER_HOURLY_LIMIT) {
                    throw new Rejection("rate_limit");
                }
            }
        }
        try (PreparedStatement count = connection.prepareStatement(
                "SELECT COUNT(*) FROM email_outbox WHERE status = 'pending'");
             ResultSet result = count.executeQuery()) {
            result.next();
            if (result.getInt(1) >= MAX_PENDING_OUTBOX) {
                throw new Rejection("queue_full");
            }
        }
    }

    private boolean nonceAlreadyUsed(Connection connection, String nonceHash) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT 1 FROM email_messages WHERE auth_nonce_hash = ?")) {
            select.setString(1, nonceHash);
            try (ResultSet result = select.executeQuery()) {
                return result.next();
            }
        }
    }

    private void insertMessage(Connection connection, String id, String key, String fingerprint,
                               String senderHash, String nonceHash, Long actorId) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO email_messages
                (id, envelope_key, fingerprint, sender_hash, auth_nonce_hash, actor_id, status, result_code, created_at)
                VALUES (?, ?, ?, ?, ?, ?, 'processing', 'processing', ?)
                """)) {
            setUuid(insert, 1, id);
            insert.setString(2, key);
            insert.setString(3, fingerprint);
            insert.setString(4, senderHash);
            insert.setString(5, nonceHash);
            if (actorId == null) {
                insert.setNull(6, java.sql.Types.BIGINT);
            } else {
                insert.setLong(6, actorId);
            }
            insert.setTimestamp(7, nowTimestamp());
            insert.executeUpdate();
        }
    }

    private void updateMessage(Connection connection, String id, String command,
                               String status, String resultCode) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE email_messages SET command = ?, status = ?, result_code = ? WHERE id = ?")) {
            update.setString(1, command);
            update.setString(2, status);
            update.setString(3, resultCode);
            setUuid(update, 4, id);
            update.executeUpdate();
        }
    }

    private void insertOutbox(Connection connection, String id, String messageId,
                              String recipient, String body) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO email_outbox
                (id, message_id, recipient, body, status, attempts, available_at, created_at)
                VALUES (?, ?, ?, ?, 'pending', 0, ?, ?)
                """)) {
            Timestamp now = nowTimestamp();
            setUuid(insert, 1, id);
            setUuid(insert, 2, messageId);
            insert.setString(3, recipient);
            insert.setString(4, body);
            insert.setTimestamp(5, now);
            insert.setTimestamp(6, now);
            insert.executeUpdate();
        }
    }

    private boolean recordRejected(String id, String event, SQLException exception) {
        try (Connection connection = connections.open()) {
            audit(connection, id, event, exception == null ? null : diagnostic(exception));
            return true;
        } catch (SQLException ignored) {
            // Rejections remain generic even when audit storage is unavailable.
            return false;
        }
    }

    private void audit(Connection connection, String id, String event, String diagnostic) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO email_audit_events (correlation_id, event, diagnostic, created_at)
                VALUES (?, ?, ?, ?)
                """)) {
            setUuid(insert, 1, id);
            insert.setString(2, event);
            insert.setString(3, diagnostic);
            insert.setTimestamp(4, nowTimestamp());
            insert.executeUpdate();
        }
    }

    private String safeCommandError(String code) {
        return switch (code) {
            case "forbidden" -> "Acceso denegado. Este comando requiere autenticación y permisos.";
            case "unknown_command" -> "Comando no reconocido. Consulte AYUDA[].";
            default -> "Comando inválido. Revise la sintaxis y los parámetros con AYUDA[].";
        };
    }

    private String diagnostic(SQLException exception) {
        String value = exception.getClass().getName() + ":" + exception.getErrorCode();
        return value.length() <= 255 ? value : value.substring(0, 255);
    }

    private void attachPublishedFile(Connection connection, UUID outboxId, String productCode) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO email_outbox_attachments
                (outbox_id, academic_product_file_id, filename, mime_type, size_bytes, sha256)
                SELECT ?, f.id, f.original_name, f.mime_type, f.size_bytes, f.sha256
                FROM academic_products p
                JOIN academic_product_files f ON f.academic_product_id=p.id
                WHERE p.code=? AND p.status='published' AND p.published_at IS NOT NULL
                  AND f.is_active=TRUE AND f.is_primary=TRUE
                  AND f.id=(SELECT f2.id FROM academic_product_files f2
                    WHERE f2.academic_product_id=p.id AND f2.is_active=TRUE AND f2.is_primary=TRUE
                    ORDER BY f2.version DESC,f2.id DESC LIMIT 1)
                """)) {
            insert.setObject(1, outboxId);
            insert.setString(2, productCode);
            if (insert.executeUpdate() != 1) throw new SQLException("published attachment no longer available");
        }
    }

    private String diagnostic(Exception exception) {
        if (exception instanceof SQLException sqlException) {
            return diagnostic(sqlException);
        }
        // Preserve structured failure information, never provider text or credentials.
        StringBuilder details = new StringBuilder(exception.getClass().getSimpleName());
        Throwable current = exception;
        java.util.Set<Throwable> visited = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (int depth = 0; current != null && depth < 6 && visited.add(current); depth++) {
            if (current instanceof org.eclipse.angus.mail.smtp.SMTPSendFailedException smtp) {
                details.append(":smtp=").append(smtp.getReturnCode());
            }
            Throwable next = current.getCause();
            if (next == null && current instanceof jakarta.mail.MessagingException mail) {
                next = mail.getNextException();
            }
            if (next != null) details.append(">").append(next.getClass().getSimpleName());
            current = next;
        }
        String value = details.toString();
        return value.length() <= 255 ? value : value.substring(0, 255);
    }

    private String truncateUtf8(String value, int maxBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    String phpJson(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        if (value instanceof Map<?, ?> values) {
            return "{" + values.entrySet().stream()
                    .map(entry -> phpJson(entry.getKey().toString()) + ":" + phpJson(entry.getValue()))
                    .collect(java.util.stream.Collectors.joining(",")) + "}";
        }
        if (value instanceof List<?> values) {
            return "[" + values.stream().map(this::phpJson).collect(java.util.stream.Collectors.joining(",")) + "]";
        }
        String text = value.toString();
        StringBuilder encoded = new StringBuilder("\"");
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            switch (codePoint) {
                case '"' -> encoded.append("\\\"");
                case '\\' -> encoded.append("\\\\");
                case '/' -> encoded.append("\\/");
                case '\b' -> encoded.append("\\b");
                case '\f' -> encoded.append("\\f");
                case '\n' -> encoded.append("\\n");
                case '\r' -> encoded.append("\\r");
                case '\t' -> encoded.append("\\t");
                default -> {
                    if (codePoint < 0x20 || codePoint > 0x7e) {
                        char[] chars = Character.toChars(codePoint);
                        for (char character : chars) {
                            encoded.append(String.format("\\u%04x", (int) character));
                        }
                    } else {
                        encoded.append((char) codePoint);
                    }
                }
            }
        }
        return encoded.append('"').toString();
    }

    private Object jsonValue(JsonNode value) {
        if (value.isArray()) {
            List<Object> items = new ArrayList<>();
            value.forEach(item -> items.add(jsonValue(item)));
            return items;
        }
        if (value.isObject()) {
            java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
            value.fields().forEachRemaining(field -> fields.put(field.getKey(), jsonValue(field.getValue())));
            return fields;
        }
        if (value.isTextual()) return value.textValue();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isNull()) return null;
        return value.numberValue();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private Timestamp nowTimestamp() {
        return Timestamp.valueOf(now());
    }

    private void setUuid(PreparedStatement statement, int index, String value) throws SQLException {
        statement.setObject(index, UUID.fromString(value));
    }

    record IngestResult(String id, String status, String resultCode) {}

    private record ExistingMessage(String id, String fingerprint, String resultCode) {}

    private static final class Rejection extends Exception {
        private final String reason;

        Rejection(String reason) {
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }
}
