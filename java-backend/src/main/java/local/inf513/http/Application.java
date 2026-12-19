package local.inf513.http;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.command.CommandParser;
import local.inf513.command.PublicCommands;
import local.inf513.config.Config;
import local.inf513.email.inbound.DurableInboundQueue;
import local.inf513.email.inbound.EmailEnvelopeDecoder;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import local.inf513.email.inbound.MailboxPoller;
import local.inf513.email.inbound.Pop3MailboxSource;
import local.inf513.email.inbound.ProcessedMailboxUids;
import local.inf513.email.inbound.Rfc822EmailAdapter;
import local.inf513.email.outbound.EmailDeliveryTransport;
import local.inf513.email.outbound.LocalEmailDeliveryTransport;
import local.inf513.email.outbound.SmtpEmailDeliveryTransport;
import local.inf513.email.pipeline.EmailPipeline;
import local.inf513.storage.PrivateAttachmentStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;

public final class Application {
    private static final int MAX_REQUEST_BYTES = 32_768;
    private static final int MAX_RAW_EMAIL_BYTES = Rfc822EmailAdapter.MAX_RAW_BYTES;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static Config config;

    private Application() {}

    public static void main(String[] args) throws IOException {
        config = Config.load();
        String host = config.required("DB_HOST");
        String port = config.required("DB_PORT");
        String database = config.required("DB_DATABASE");
        String username = config.required("DB_USERNAME");
        String password = config.required("DB_PASSWORD");
        String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + database;
        Properties dbProperties = new Properties();
        dbProperties.setProperty("user", username);
        dbProperties.setProperty("password", password);
        dbProperties.setProperty("connectTimeout",
                Integer.toString(config.integer("DB_CONNECT_TIMEOUT_SECONDS", 10, 1, 120)));
        dbProperties.setProperty("socketTimeout",
                Integer.toString(config.integer("DB_SOCKET_TIMEOUT_SECONDS", 30, 1, 300)));
        boolean localEnvironment = java.util.Set.of("local", "testing")
                .contains(config.getOrDefault("APP_ENV", "production"));
        Map<String, String> configuredTrustKeys = trustKeys(config.getOrDefault("P1_EMAIL_TRUST_KEYS", ""));
        PublicCommands publicCommands = new PublicCommands(
                () -> DriverManager.getConnection(jdbcUrl, dbProperties));
        EmailEnvelopeDecoder emailIngress = new EmailEnvelopeDecoder(
                config.getOrDefault("P1_EMAIL_RECIPIENT", "repository@p1.invalid"),
                config.getOrDefault("P1_EMAIL_ORIGIN_DOMAINS", "example.invalid"));
        EnvelopeAuthenticator authenticator = new EnvelopeAuthenticator(
                configuredTrustKeys, localEnvironment);
        EmailPipeline emailPipeline = new EmailPipeline(
                () -> DriverManager.getConnection(jdbcUrl, dbProperties),
                emailIngress, authenticator, new CommandParser(), publicCommands,
                deliveryTransport(), new PrivateAttachmentStore(Path.of(
                        config.getOrDefault("P1_PRIVATE_STORAGE_ROOT", "/var/lib/p1/private/academic"))));
        String queueRoot = config.getOrDefault("P1_INBOUND_QUEUE_ROOT", "/var/lib/p1/inbound");
        String queueKey = config.required("P1_INBOUND_QUEUE_KEY");
        DurableInboundQueue inboundQueue = new DurableInboundQueue(Path.of(queueRoot), queueKey);
        var replayWorker = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "inbound-queue-replay");
            thread.setDaemon(true);
            return thread;
        });
        replayWorker.scheduleWithFixedDelay(() -> {
            try {
                inboundQueue.replay(emailPipeline);
            } catch (IOException ignored) {
                // Keep the durable record for the next retry/operator inspection.
            }
        }, 5, 10, java.util.concurrent.TimeUnit.SECONDS);
        if (config.bool("P1_POP_ENABLED", false)) {
            Pop3MailboxSource mailboxSource = new Pop3MailboxSource(
                    config.required("P1_POP_HOST"),
                    config.integer("P1_POP_PORT", 995, 1, 65535),
                    config.required("P1_POP_USERNAME"),
                    config.required("P1_POP_PASSWORD"),
                    config.bool("P1_POP_SSL", true),
                    config.bool("P1_POP_STARTTLS", false),
                    config.integer("P1_POP_TIMEOUT_MS", 10000, 100, 120000));
            int pollInterval = config.integer("P1_POP_POLL_INTERVAL_SECONDS", 30, 10, 86_400);
            ProcessedMailboxUids mailboxUids = new ProcessedMailboxUids(
                    Path.of(queueRoot, "pop3-processed"), queueKey);
            var mailboxWorker = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "pop3-inbound-poller");
                thread.setDaemon(true);
                return thread;
            });
            mailboxWorker.scheduleWithFixedDelay(
                    new MailboxPoller(mailboxSource, mailboxUids, inboundQueue, emailPipeline),
                    0, pollInterval, java.util.concurrent.TimeUnit.SECONDS);
            mailboxWorker.scheduleWithFixedDelay(() -> {
                try {
                    emailPipeline.drain(20);
                } catch (SQLException ignored) {
                    System.err.println("Outbox drain failed; retry will occur after the configured interval.");
                }
            }, pollInterval, pollInterval, java.util.concurrent.TimeUnit.SECONDS);
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", 8080), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/health/live", exchange -> send(exchange, 200, "{\"status\":\"ok\"}"));
        server.createContext("/health/ready", exchange -> {
            int status = 200;
            String response = "{\"status\":\"ready\",\"database\":\"ok\"}";
            try {
                try (Connection connection = DriverManager.getConnection(jdbcUrl, dbProperties);
                     PreparedStatement statement = connection.prepareStatement("SELECT 1");
                     ResultSet result = statement.executeQuery()) {
                    if (!result.next() || result.getInt(1) != 1) {
                        throw new SQLException("Readiness query returned no result");
                    }
                }
            } catch (SQLException exception) {
                status = 503;
                response = "{\"status\":\"not_ready\",\"database\":\"unavailable\"}";
            }
            send(exchange, status, response);
        });
        server.createContext("/commands/public", exchange -> {
            if (!localEnvironment) {
                send(exchange, 404, "{\"status\":\"error\",\"result_code\":\"not_found\"}");
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                send(exchange, 405, "{\"status\":\"error\",\"result_code\":\"method_not_allowed\"}");
                return;
            }
            try {
                byte[] input = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
                if (input.length > MAX_REQUEST_BYTES) {
                    send(exchange, 413, "{\"status\":\"error\",\"result_code\":\"payload_too_large\"}");
                    return;
                }
                JsonNode envelope = JSON.readTree(input);
                if (envelope == null || !envelope.isObject() || !envelope.has("subject")
                        || !envelope.get("subject").isTextual()
                        || envelope.size() != 1) {
                    send(exchange, 400, "{\"status\":\"error\",\"result_code\":\"invalid_request\"}");
                    return;
                }
                CommandParser parser = new CommandParser();
                CommandParser.ParsedCommand parsed = parser.parse(envelope.get("subject").textValue());
                String result = publicCommands.execute(parsed);
                ObjectNode response = JSON.createObjectNode();
                response.put("status", "completed");
                response.put("result_code", "ok");
                response.put("result", result);
                send(exchange, 200, JSON.writeValueAsString(response));
            } catch (CommandParser.CommandException exception) {
                send(exchange, 400, "{\"status\":\"error\",\"result_code\":\""
                        + exception.code() + "\"}");
            } catch (IOException exception) {
                send(exchange, 400, "{\"status\":\"error\",\"result_code\":\"invalid_request\"}");
            } catch (SQLException exception) {
                send(exchange, 503, "{\"status\":\"error\",\"result_code\":\"service_unavailable\"}");
            }
        });
        server.createContext("/email/ingest",
                exchange -> ingestEmail(exchange, emailPipeline, inboundQueue, false, localEnvironment));
        server.createContext("/email/ingest/signed-local",
                exchange -> ingestEmail(exchange, emailPipeline, inboundQueue, true, localEnvironment));
        server.createContext("/email/drain", exchange -> {
            if (!localEnvironment) {
                send(exchange, 404, "{\"status\":\"error\",\"result_code\":\"not_found\"}");
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                send(exchange, 405, "{\"status\":\"error\",\"result_code\":\"method_not_allowed\"}");
                return;
            }
            int limit = 20;
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.startsWith("limit=")) {
                try {
                    limit = Integer.parseInt(query.substring("limit=".length()));
                } catch (NumberFormatException exception) {
                    send(exchange, 400, "{\"status\":\"error\",\"result_code\":\"invalid_limit\"}");
                    return;
                }
            }
            try {
                int processed = emailPipeline.drain(limit);
                send(exchange, 200, "{\"processed\":" + processed + "}");
            } catch (IllegalArgumentException exception) {
                send(exchange, 400, "{\"status\":\"error\",\"result_code\":\"invalid_limit\"}");
            } catch (SQLException exception) {
                send(exchange, 503, "{\"status\":\"error\",\"result_code\":\"service_unavailable\"}");
            }
        });
        server.start();
    }

    private static void send(com.sun.net.httpserver.HttpExchange exchange, int status, String response)
            throws IOException {
        byte[] body = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static void ingestEmail(com.sun.net.httpserver.HttpExchange exchange,
                                    EmailPipeline pipeline, DurableInboundQueue queue, boolean signedMode,
                                    boolean localEnvironment) throws IOException {
        if (!localEnvironment) {
            send(exchange, 404, "{\"status\":\"error\",\"result_code\":\"not_found\"}");
            return;
        }
        if (!"POST".equals(exchange.getRequestMethod())) {
            send(exchange, 405, "{\"status\":\"error\",\"result_code\":\"method_not_allowed\"}");
            return;
        }
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        boolean jsonEnvelope = contentType == null
                || contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json");
        int inputLimit = MAX_RAW_EMAIL_BYTES;
        byte[] input = exchange.getRequestBody().readNBytes(inputLimit + 1);
        if (input.length > inputLimit) {
            send(exchange, 413, "{\"status\":\"error\",\"result_code\":\"message_size\"}");
            return;
        }
        String payload;
        try {
            if (jsonEnvelope) {
                payload = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(input)).toString();
            } else {
                payload = new Rfc822EmailAdapter().toEnvelope(input);
            }
        } catch (CharacterCodingException exception) {
            EmailPipeline.IngestResult result = pipeline.rejectIngress("headers");
            sendIngestResult(exchange, result);
            return;
        } catch (EmailEnvelopeDecoder.EnvelopeException exception) {
            EmailPipeline.IngestResult result = pipeline.rejectIngress(exception.reason());
            sendIngestResult(exchange, result);
            return;
        }
        EmailPipeline.IngestResult result = pipeline.ingest(payload, signedMode);
        if (!"unavailable".equals(result.resultCode())) {
            sendIngestResult(exchange, result);
            return;
        }
        try {
            String id = queue.enqueue(payload, signedMode);
            send(exchange, 202, "{\"id\":\"" + id + "\",\"status\":\"queued\",\"result_code\":\"pending\"}");
        } catch (DurableInboundQueue.QueueFullException exception) {
            send(exchange, 503, "{\"status\":\"error\",\"result_code\":\"queue_full\"}");
        } catch (IOException exception) {
            send(exchange, 503, "{\"status\":\"error\",\"result_code\":\"queue_unavailable\"}");
        }
    }

    private static void sendIngestResult(com.sun.net.httpserver.HttpExchange exchange,
                                         EmailPipeline.IngestResult result) throws IOException {
        ObjectNode response = JSON.createObjectNode();
        response.put("id", result.id());
        response.put("status", result.status());
        response.put("result_code", result.resultCode());
        send(exchange, 200, JSON.writeValueAsString(response));
    }

    private static Map<String, String> trustKeys(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = JSON.readTree(json);
            if (node == null || !node.isObject()) {
                throw new IllegalStateException("Email trust-key configuration must be a JSON object.");
            }
            java.util.Map<String, String> keys = new java.util.HashMap<>();
            node.fields().forEachRemaining(field -> {
                if (!field.getValue().isTextual()) {
                    throw new IllegalStateException("Email trust-key configuration is invalid.");
                }
                keys.put(field.getKey().toLowerCase(java.util.Locale.ROOT),
                        field.getValue().textValue());
            });
            return Map.copyOf(keys);
        } catch (IOException exception) {
            throw new IllegalStateException("Email trust-key configuration is invalid.");
        }
    }

    private static EmailDeliveryTransport deliveryTransport() {
        String selected = config.getOrDefault("P1_EMAIL_TRANSPORT", "local");
        if (selected.equalsIgnoreCase("local")) {
            return new LocalEmailDeliveryTransport();
        }
        if (!selected.equalsIgnoreCase("smtp")) {
            throw new IllegalStateException("P1_EMAIL_TRANSPORT must be local or smtp");
        }
        int port = config.integer("P1_EMAIL_SMTP_PORT", 587, 1, 65535);
        int timeout = config.integer("P1_EMAIL_SMTP_TIMEOUT_MS", 10000, 100, 120000);
        return new SmtpEmailDeliveryTransport(
                config.required("P1_EMAIL_SMTP_HOST"), port,
                optionalEnv("P1_EMAIL_SMTP_USERNAME"), optionalEnv("P1_EMAIL_SMTP_PASSWORD"),
                config.required("P1_EMAIL_SMTP_FROM"),
                config.bool("P1_EMAIL_SMTP_STARTTLS", true),
                config.bool("P1_EMAIL_SMTP_SSL", false), timeout,
                Path.of(config.getOrDefault("P1_PRIVATE_STORAGE_ROOT", "/var/lib/p1/private/academic")));
    }

    private static String optionalEnv(String name) {
        return config.get(name);
    }
}
