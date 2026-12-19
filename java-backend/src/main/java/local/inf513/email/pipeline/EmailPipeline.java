package local.inf513.email.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.command.CommandParser;
import local.inf513.command.CommandRouter;
import local.inf513.command.PublicCommands;
import local.inf513.db.ConnectionFactory;
import local.inf513.email.inbound.EmailEnvelopeDecoder;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import local.inf513.email.outbound.EmailDeliveryTransport;
import local.inf513.email.outbound.LocalEmailDeliveryTransport;
import local.inf513.storage.PrivateAttachmentStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class EmailPipeline {
    private static final int MAX_REPLY_BYTES = 20_000;

    private final ConnectionFactory connections;
    private final EmailEnvelopeDecoder ingress;
    private final EnvelopeAuthenticator authenticator;
    private final CommandParser parser;
    private final CommandRouter commands;
    private final PrivateAttachmentStore attachmentStore;
    private final EmailAdmissionRepository repository;
    private final OutboxDrainer drainer;

    public EmailPipeline(ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                         EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands) {
        this(connections, ingress, authenticator, parser, commands, new LocalEmailDeliveryTransport());
    }

    public EmailPipeline(ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                         EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands,
                         EmailDeliveryTransport delivery) {
        this(connections, ingress, authenticator, parser, commands, delivery, null);
    }

    public EmailPipeline(ConnectionFactory connections, EmailEnvelopeDecoder ingress,
                         EnvelopeAuthenticator authenticator, CommandParser parser, PublicCommands commands,
                         EmailDeliveryTransport delivery, PrivateAttachmentStore attachmentStore) {
        this.connections = connections;
        this.ingress = ingress;
        this.authenticator = authenticator;
        this.parser = parser;
        this.commands = new CommandRouter(commands, connections);
        this.attachmentStore = attachmentStore;
        this.repository = new EmailAdmissionRepository(connections);
        this.drainer = new OutboxDrainer(connections, delivery, this.repository);
    }

    public IngestResult ingest(String rawEnvelope) {
        return ingest(rawEnvelope, false);
    }

    public IngestResult ingest(String rawEnvelope, boolean signedMode) {
        String correlationId = UUID.randomUUID().toString();
        EmailEnvelopeDecoder.EmailEnvelope envelope;
        try {
            envelope = ingress.decode(rawEnvelope);
        } catch (EmailEnvelopeDecoder.EnvelopeException exception) {
            boolean persisted = repository.recordRejected(correlationId, exception.reason(), null);
            return new IngestResult(correlationId, "rejected", persisted ? "rejected" : "unavailable");
        }

        List<String> storedKeys = new ArrayList<>();
        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                repository.lockAdmission(connection);
                EnvelopeAuthenticator.Actor actor;
                try {
                    actor = authenticator.authenticate(envelope, signedMode, connection);
                } catch (EnvelopeAuthenticator.AuthenticationException exception) {
                    throw new EmailAdmissionRepository.Rejection(exception.reason());
                }
                String key = EmailJsonCanonicalizer.sha256(EmailJsonCanonicalizer.phpJson(
                        List.of(signedMode, envelope.from(), envelope.to(), envelope.messageId())));
                String fingerprint = EmailJsonCanonicalizer.sha256(EmailJsonCanonicalizer.phpJson(List.of(
                        envelope.rawSubject(), envelope.body(), EmailJsonCanonicalizer.jsonValue(envelope.attachments()))));
                EmailAdmissionRepository.ExistingMessage existing = repository.findByKey(connection, key);
                if (existing != null) {
                    if (!MessageDigest.isEqual(
                            existing.fingerprint().getBytes(StandardCharsets.US_ASCII),
                            fingerprint.getBytes(StandardCharsets.US_ASCII))) {
                        throw new EmailAdmissionRepository.Rejection("message_conflict");
                    }
                    repository.audit(connection, existing.id(), "duplicate", null);
                    connection.commit();
                    return new IngestResult(existing.id(), "duplicate", existing.resultCode());
                }

                String nonceHash = actor == null ? null : actor.nonceHash();
                if (nonceHash != null && repository.nonceAlreadyUsed(connection, nonceHash)) {
                    throw new EmailAdmissionRepository.Rejection("replay");
                }
                repository.enforceAdmissionLimits(connection, envelope.from());
                String senderHash = EmailJsonCanonicalizer.sha256(envelope.from());
                repository.insertMessage(connection, correlationId, key, fingerprint, senderHash, nonceHash,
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
                    repository.audit(connection, correlationId, resultCode,
                            EmailJsonCanonicalizer.diagnostic(exception));
                } finally {
                    try {
                        connection.releaseSavepoint(commandSavepoint);
                    } catch (SQLException ignored) {
                        // Some drivers release savepoints automatically on rollback.
                    }
                }

                repository.updateMessage(connection, correlationId, command, status, resultCode);
                String reply = ("completed".equals(status) ? "Éxito" : "Error")
                        + "\nReferencia: " + correlationId + "\n"
                        + EmailJsonCanonicalizer.truncateUtf8(resultBody, MAX_REPLY_BYTES);
                UUID outboxId = UUID.randomUUID();
                repository.insertOutbox(connection, outboxId.toString(), correlationId, envelope.from(), reply);
                if ("completed".equals(status) && "ARCHIVO_DESCARGAR".equals(command)) {
                    repository.attachPublishedFile(connection, outboxId, downloadCode);
                }
                repository.audit(connection, correlationId, resultCode, null);
                connection.commit();
                return new IngestResult(correlationId, status, resultCode);
            } catch (EmailAdmissionRepository.Rejection rejection) {
                connection.rollback();
                repository.audit(connection, correlationId, rejection.reason(), null);
                connection.commit();
                return new IngestResult(correlationId, "rejected", "rejected");
            } catch (SQLException exception) {
                connection.rollback();
                storedKeys.forEach(attachmentStore == null ? keyValue -> {} : attachmentStore::delete);
                repository.recordRejected(correlationId, "ingress_failure", exception);
                return new IngestResult(correlationId, "rejected", "unavailable");
            }
        } catch (SQLException exception) {
            storedKeys.forEach(attachmentStore == null ? keyValue -> {} : attachmentStore::delete);
            repository.recordRejected(correlationId, "ingress_failure", exception);
            return new IngestResult(correlationId, "rejected", "unavailable");
        }
    }

    public IngestResult rejectIngress(String reason) {
        String correlationId = UUID.randomUUID().toString();
        boolean persisted = repository.recordRejected(correlationId, reason, null);
        return new IngestResult(correlationId, "rejected", persisted ? "rejected" : "unavailable");
    }

    public int drain(int requestedLimit) throws SQLException {
        return drainer.drain(requestedLimit);
    }

    String phpJson(Object value) {
        return EmailJsonCanonicalizer.phpJson(value);
    }

    private String safeCommandError(String code) {
        return switch (code) {
            case "forbidden" -> "Acceso denegado. Este comando requiere autenticación y permisos.";
            case "unknown_command" -> "Comando no reconocido. Consulte AYUDA[].";
            default -> "Comando inválido. Revise la sintaxis y los parámetros con AYUDA[].";
        };
    }

    public record IngestResult(String id, String status, String resultCode) {}
}
