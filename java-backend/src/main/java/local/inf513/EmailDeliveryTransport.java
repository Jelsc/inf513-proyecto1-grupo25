package local.inf513;

import java.sql.Connection;

interface EmailDeliveryTransport {
    void deliver(Connection connection, String outboxId, String messageId,
                 String recipient, String body) throws Exception;
}
