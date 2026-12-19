package local.inf513.email.pipeline;

import local.inf513.db.ConnectionFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** JDBC persistence for email admission locking, deduplication, rate limits, outbox inserts, and audit events. */
final class EmailAdmissionRepository {
    private static final int SENDER_HOURLY_LIMIT = 30;
    private static final int MAX_PENDING_OUTBOX = 1000;

    private final ConnectionFactory connections;

    EmailAdmissionRepository(ConnectionFactory connections) {
        this.connections = connections;
    }

    void lockAdmission(Connection connection) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT id FROM email_admission WHERE id = 1 FOR UPDATE");
             ResultSet result = lock.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("admission row missing");
            }
        }
    }

    ExistingMessage findByKey(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, fingerprint, result_code FROM email_messages WHERE envelope_key = ?")) {
            select.setString(1, key);
            try (ResultSet result = select.executeQuery()) {
                return result.next() ? new ExistingMessage(
                        result.getString("id"), result.getString("fingerprint"), result.getString("result_code")) : null;
            }
        }
    }

    void enforceAdmissionLimits(Connection connection, String sender) throws SQLException, Rejection {
        String senderHash = EmailJsonCanonicalizer.sha256(sender);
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

    boolean nonceAlreadyUsed(Connection connection, String nonceHash) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT 1 FROM email_messages WHERE auth_nonce_hash = ?")) {
            select.setString(1, nonceHash);
            try (ResultSet result = select.executeQuery()) {
                return result.next();
            }
        }
    }

    void insertMessage(Connection connection, String id, String key, String fingerprint,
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

    void updateMessage(Connection connection, String id, String command,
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

    void insertOutbox(Connection connection, String id, String messageId,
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

    void attachPublishedFile(Connection connection, UUID outboxId, String productCode) throws SQLException {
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

    boolean recordRejected(String id, String event, SQLException exception) {
        try (Connection connection = connections.open()) {
            audit(connection, id, event, exception == null ? null : EmailJsonCanonicalizer.diagnostic(exception));
            return true;
        } catch (SQLException ignored) {
            // Rejections remain generic even when audit storage is unavailable.
            return false;
        }
    }

    void audit(Connection connection, String id, String event, String diagnostic) throws SQLException {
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

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    static Timestamp nowTimestamp() {
        return Timestamp.valueOf(now());
    }

    static void setUuid(PreparedStatement statement, int index, String value) throws SQLException {
        statement.setObject(index, UUID.fromString(value));
    }

    record ExistingMessage(String id, String fingerprint, String resultCode) {}

    static final class Rejection extends Exception {
        private final String reason;

        Rejection(String reason) {
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }
}
