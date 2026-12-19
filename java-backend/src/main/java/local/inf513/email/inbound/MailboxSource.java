package local.inf513.email.inbound;

public interface MailboxSource {
    void poll(ProcessedMailboxUids processed, int maximumNewMessages, MailboxHandler handler) throws Exception;

    record MailboxMessage(String uid, byte[] rawMessage, String rejectionReason) {}

    @FunctionalInterface
    interface MailboxHandler {
        void accept(MailboxMessage message) throws Exception;
    }
}
