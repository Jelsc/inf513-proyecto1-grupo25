package local.inf513.email.outbound;

import java.sql.Connection;

public interface EmailDeliveryTransport {
    void deliver(Connection connection, String outboxId, String messageId,
                 String recipient, String body) throws Exception;
}
