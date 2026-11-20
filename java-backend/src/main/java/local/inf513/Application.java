package local.inf513;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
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
    private static final ObjectMapper JSON = new ObjectMapper();

    private Application() {}

    public static void main(String[] args) throws IOException {
        String host = requiredEnv("DB_HOST");
        String port = requiredEnv("DB_PORT");
        String database = requiredEnv("DB_DATABASE");
        String username = requiredEnv("DB_USERNAME");
        String password = requiredEnv("DB_PASSWORD");
        String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + database;
        Properties dbProperties = new Properties();
        dbProperties.setProperty("user", username);
        dbProperties.setProperty("password", password);
        boolean localEnvironment = java.util.Set.of("local", "testing")
                .contains(System.getenv().getOrDefault("APP_ENV", "production"));
        PublicCommands publicCommands = new PublicCommands(
                () -> DriverManager.getConnection(jdbcUrl, dbProperties));
        EmailEnvelopeDecoder emailIngress = new EmailEnvelopeDecoder(
                System.getenv().getOrDefault("P1_EMAIL_RECIPIENT", "repository@p1.invalid"),
                System.getenv().getOrDefault("P1_EMAIL_ORIGIN_DOMAINS", "example.invalid"));
        EnvelopeAuthenticator authenticator = new EnvelopeAuthenticator(
                trustKeys(System.getenv().getOrDefault("P1_EMAIL_TRUST_KEYS", "")), localEnvironment);
        EmailPipeline emailPipeline = new EmailPipeline(
                () -> DriverManager.getConnection(jdbcUrl, dbProperties),
                emailIngress, authenticator, new CommandParser(), publicCommands);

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
                exchange -> ingestEmail(exchange, emailPipeline, false, localEnvironment));
        server.createContext("/email/ingest/signed-local",
                exchange -> ingestEmail(exchange, emailPipeline, true, localEnvironment));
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
                                    EmailPipeline pipeline, boolean signedMode,
                                    boolean localEnvironment) throws IOException {
        if (!localEnvironment) {
            send(exchange, 404, "{\"status\":\"error\",\"result_code\":\"not_found\"}");
            return;
        }
        if (!"POST".equals(exchange.getRequestMethod())) {
            send(exchange, 405, "{\"status\":\"error\",\"result_code\":\"method_not_allowed\"}");
            return;
        }
        byte[] input = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (input.length > MAX_REQUEST_BYTES) {
            send(exchange, 413, "{\"status\":\"error\",\"result_code\":\"message_size\"}");
            return;
        }
        String payload;
        try {
            payload = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(input)).toString();
        } catch (CharacterCodingException exception) {
            EmailPipeline.IngestResult result = pipeline.rejectIngress("headers");
            sendIngestResult(exchange, result);
            return;
        }
        sendIngestResult(exchange, pipeline.ingest(payload, signedMode));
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

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required environment variable is missing: " + name);
        }
        return value;
    }
}
