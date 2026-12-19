package local.inf513.email.inbound;

import local.inf513.email.pipeline.EmailPipeline;

import java.io.IOException;

/** Polls a POP3 source and acknowledges UIDs only after DB persistence or spool persistence. */
public final class MailboxPoller implements Runnable {
    private static final int MAX_NEW_MESSAGES_PER_POLL = 100;
    private final MailboxSource source;
    private final ProcessedMailboxUids processed;
    private final DurableInboundQueue queue;
    private final EmailPipeline pipeline;

    public MailboxPoller(MailboxSource source, ProcessedMailboxUids processed,
                         DurableInboundQueue queue, EmailPipeline pipeline) {
        this.source = source;
        this.processed = processed;
        this.queue = queue;
        this.pipeline = pipeline;
    }

    public int pollOnce() throws Exception {
        processedCountThisPoll = 0;
        source.poll(processed, MAX_NEW_MESSAGES_PER_POLL, this::process);
        return processedCountThisPoll;
    }

    private int processedCountThisPoll;

    private void process(MailboxSource.MailboxMessage message) throws Exception {
        if (processed.contains(message.uid())) return;
        if (message.rejectionReason() != null) {
            EmailPipeline.IngestResult rejected = pipeline.rejectIngress(message.rejectionReason());
            if ("unavailable".equals(rejected.resultCode())) {
                throw new IOException("Database unavailable; POP3 UID left unacknowledged");
            }
            processed.mark(message.uid());
            processedCountThisPoll++;
            return;
        }

        String envelope;
        try {
            envelope = new Rfc822EmailAdapter().toEnvelope(message.rawMessage());
        } catch (EmailEnvelopeDecoder.EnvelopeException exception) {
            EmailPipeline.IngestResult rejected = pipeline.rejectIngress(exception.reason());
            if ("unavailable".equals(rejected.resultCode())) {
                throw new IOException("Database unavailable; POP3 UID left unacknowledged");
            }
            processed.mark(message.uid());
            processedCountThisPoll++;
            return;
        }

        // Ordinary mailbox messages are unauthenticated; the router denies private commands.
        EmailPipeline.IngestResult result = pipeline.ingest(envelope, false);
        if ("unavailable".equals(result.resultCode())) {
            queue.enqueue(envelope, false);
        }
        // If this checkpoint write fails, replay is safe: the spool key and the
        // database envelope key both deduplicate retries.
        processed.mark(message.uid());
        processedCountThisPoll++;
    }

    @Override
    public void run() {
        try {
            pollOnce();
        } catch (Exception ignored) {
            // Do not log mailbox credentials, message contents, or provider errors.
            System.err.println("POP3 poll failed; retry will occur after the configured interval.");
        }
    }
}
