package local.inf513.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import local.inf513.email.inbound.EnvelopeAuthenticator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Shared SQL, JSON parsing, authorization, and parameter validation helpers for command handlers. */
final class CommandSqlSupport {
    private static final ObjectMapper JSON = new ObjectMapper();
    static final Set<String> ADMIN = Set.of("administrator");
    static final Set<String> ACADEMIC = Set.of("administrator", "teacher", "student");

    private CommandSqlSupport() {}

    static void requireAdministrator(EnvelopeAuthenticator.Actor actor) throws CommandParser.CommandException {
        requireRole(actor, ADMIN);
    }

    static void requireRole(EnvelopeAuthenticator.Actor actor, Set<String> roles)
            throws CommandParser.CommandException {
        if (actor == null || !roles.contains(actor.role())) {
            throw new CommandParser.CommandException("forbidden");
        }
    }

    static void requireCount(List<String> parameters, int count) throws CommandParser.CommandException {
        if (parameters.size() != count) {
            invalid();
        }
    }

    static JsonNode object(String raw, Set<String> allowed) throws CommandParser.CommandException {
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isObject()) {
                invalid();
            }
            Set<String> names = new HashSet<>();
            node.fieldNames().forEachRemaining(names::add);
            if (!allowed.containsAll(names)) {
                invalid();
            }
            return node;
        } catch (IOException e) {
            invalid();
            return null;
        }
    }

    static String requiredText(JsonNode data, String key, int max) throws CommandParser.CommandException {
        JsonNode node = data.get(key);
        if (node == null || !node.isTextual() || node.textValue().isBlank() || node.textValue().length() > max) {
            invalid();
        }
        return node.textValue().strip();
    }

    static void requireText(String value, int max) throws CommandParser.CommandException {
        if (value == null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > max
                || value.codePoints().anyMatch(Character::isISOControl)) {
            invalid();
        }
    }

    static void addText(JsonNode data, String key, int max, List<String> sets, List<Object> values)
            throws CommandParser.CommandException {
        sets.add(key + " = ?");
        values.add(requiredText(data, key, max));
    }

    static long id(String value) throws CommandParser.CommandException {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {}
        invalid();
        return 0;
    }

    static long positiveId(String value) throws CommandParser.CommandException {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            invalid();
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            invalid();
            return 0;
        }
    }

    static void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if (value instanceof Timestamp t) {
                statement.setTimestamp(i + 1, t);
            } else if (value instanceof Boolean b) {
                statement.setBoolean(i + 1, b);
            } else if (value instanceof Integer number) {
                statement.setInt(i + 1, number);
            } else {
                statement.setString(i + 1, value.toString());
            }
        }
    }

    static long ownedProduct(String code, Connection connection, EnvelopeAuthenticator.Actor actor, boolean editable)
            throws SQLException, CommandParser.CommandException {
        requireRole(actor, ACADEMIC);
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT id,owner_id,status FROM academic_products WHERE code=?")) {
            s.setString(1, code);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                if (!ADMIN.contains(actor.role()) && r.getLong("owner_id") != actor.id()) {
                    throw new CommandParser.CommandException("forbidden");
                }
                if (editable && !Set.of("draft", "observed").contains(r.getString("status"))) {
                    throw new CommandParser.CommandException("invalid_state");
                }
                return r.getLong("id");
            }
        }
    }

    static long productId(String code, Connection connection) throws SQLException, CommandParser.CommandException {
        if (code == null || !code.matches("AP-[A-Za-z0-9-]{1,28}")) {
            invalid();
        }
        try (PreparedStatement s = connection.prepareStatement("SELECT id FROM academic_products WHERE code=?")) {
            s.setString(1, code);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                return r.getLong(1);
            }
        }
    }

    static boolean hasPrimary(Connection connection, long productId) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT 1 FROM academic_product_files WHERE academic_product_id=? AND is_active=TRUE AND is_primary=TRUE")) {
            s.setLong(1, productId);
            try (ResultSet r = s.executeQuery()) {
                return r.next();
            }
        }
    }

    static String safe(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    static void invalid() throws CommandParser.CommandException {
        throw new CommandParser.CommandException("parameters");
    }

    static void notFound() throws CommandParser.CommandException {
        throw new CommandParser.CommandException("not_found");
    }
}
