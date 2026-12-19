package local.inf513.email.pipeline;

import local.inf513.db.ConnectionFactory;
import local.inf513.email.outbound.EmailDeliveryTransport;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/** Drains pending email_outbox rows with transactional savepoints and exponential retry backoff. */
final class OutboxDrainer {
    private final ConnectionFactory connections;
    private final EmailDeliveryTransport delivery;
    private final EmailAdmissionRepository repository;

    OutboxDrainer(ConnectionFactory connections, EmailDeliveryTransport delivery,
                  EmailAdmissionRepository repository) {
        this.connections = connections;
        this.delivery = delivery;
        this.repository = repository;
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
                    select.setTimestamp(1, EmailAdmissionRepository.nowTimestamp());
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
                            repository.audit(connection, messageId, "delivery_failed",
                                    EmailJsonCanonicalizer.diagnostic(exception));
                        }
                        LocalDateTime retryAt = EmailAdmissionRepository.now()
                                .plusSeconds(Math.min(3600, 30L * (1L << attempts)));
                        try (PreparedStatement update = connection.prepareStatement("""
                                UPDATE email_outbox SET attempts = ?, status = ?, available_at = ? WHERE id = ?
                                """)) {
                            update.setInt(1, attempts);
                            update.setString(2, status);
                            update.setTimestamp(3, Timestamp.valueOf(retryAt));
                            EmailAdmissionRepository.setUuid(update, 4, outboxId);
                            update.executeUpdate();
                        }
                        repository.audit(connection, messageId, "outbox_" + status, null);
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
}
