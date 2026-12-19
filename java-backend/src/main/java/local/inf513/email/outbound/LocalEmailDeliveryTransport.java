package local.inf513.email.outbound;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public final class LocalEmailDeliveryTransport implements EmailDeliveryTransport {
    @Override
    public void deliver(Connection connection, String outboxId, String messageId,
                        String recipient, String body) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT 1 FROM email_local_deliveries WHERE outbox_id = ?")) {
            select.setObject(1, UUID.fromString(outboxId));
            try (ResultSet result = select.executeQuery()) {
                if (result.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO email_local_deliveries (outbox_id, delivered_at) VALUES (?, ?)")) {
            insert.setObject(1, UUID.fromString(outboxId));
            insert.setTimestamp(2, Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)));
            insert.executeUpdate();
        }
    }
}
