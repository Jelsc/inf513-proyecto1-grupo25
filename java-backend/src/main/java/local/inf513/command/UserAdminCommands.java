package local.inf513.command;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.email.inbound.EnvelopeAuthenticator;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Independently dispatchable CU1 administrator user-management handler.
 * Call within the caller's command savepoint/transaction.
 */
public final class UserAdminCommands {
    private static final Set<String> ACCOUNT_FIELDS = Set.of("name", "email", "role", "is_active");
    private static final SecureRandom RANDOM = new SecureRandom();

    public String execute(CommandParser.ParsedCommand command, Connection connection,
                          EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireAdministrator(actor);
        List<String> p = command.parameters();
        return switch (command.command()) {
            case "USUARIOS_LISTAR" -> listUsers(connection);
            case "USUARIO_CREAR" -> createUser(p, connection);
            case "USUARIO_ACTUALIZAR" -> updateUser(p, connection);
            case "USUARIO_ACTIVAR" -> setUserActive(p, connection, true);
            case "USUARIO_DESACTIVAR" -> setUserActive(p, connection, false);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String listUsers(Connection c) throws SQLException {
        List<String> lines = new ArrayList<>();
        lines.add("Usuarios (máximo 20):");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT u.id, p.name, u.email, r.name AS role, u.is_active, u.created_at
                FROM users u JOIN persons p ON p.id = u.person_id
                JOIN roles r ON r.id = u.role_id ORDER BY p.name LIMIT 20
                """); ResultSet r = s.executeQuery()) {
            while (r.next()) lines.add(userLine(r));
        }
        return String.join("\n", lines);
    }

    private String createUser(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 1);
        JsonNode data = CommandSqlSupport.object(p.get(0), ACCOUNT_FIELDS);
        String name = CommandSqlSupport.requiredText(data, "name", 200);
        String email = CommandSqlSupport.requiredText(data, "email", 255).toLowerCase(java.util.Locale.ROOT);
        if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) CommandSqlSupport.invalid();
        String role = CommandSqlSupport.requiredText(data, "role", 32);
        if (!Set.of("teacher", "student").contains(role)) CommandSqlSupport.invalid();
        boolean active = booleanValue(data, "is_active", true);
        String password = randomPasswordHash();
        Timestamp now = Timestamp.from(Instant.now());
        long personId;
        try (PreparedStatement s = c.prepareStatement(
                "INSERT INTO persons(name) VALUES (?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
            s.setString(1, name);
            s.executeUpdate();
            try (ResultSet r = s.getGeneratedKeys()) { r.next(); personId = r.getLong(1); }
        }
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO users (person_id, email, password, role_id, is_active, created_at, updated_at)
                VALUES (?, ?, ?, (SELECT id FROM roles WHERE name = ?), ?, ?, ?)
                """)) {
            s.setLong(1, personId); s.setString(2, email); s.setString(3, password);
            s.setString(4, role); s.setBoolean(5, active); s.setTimestamp(6, now); s.setTimestamp(7, now);
            s.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) CommandSqlSupport.invalid();
            throw e;
        }
        try (PreparedStatement s = c.prepareStatement("""
                SELECT u.id, p.name, u.email, r.name AS role, u.is_active, u.created_at
                FROM users u JOIN persons p ON p.id = u.person_id
                JOIN roles r ON r.id = u.role_id WHERE u.email = ?
                """)) {
            s.setString(1, email);
            try (ResultSet r = s.executeQuery()) {
                r.next();
                return "Usuario creado: " + userLine(r);
            }
        }
    }

    private String updateUser(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 2);
        long id = CommandSqlSupport.id(p.get(0));
        JsonNode data = CommandSqlSupport.object(p.get(1), union(ACCOUNT_FIELDS, Set.of("password")));
        if (data.size() == 0) CommandSqlSupport.invalid();
        List<String> sets = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (data.has("name")) {
            String name = CommandSqlSupport.requiredText(data, "name", 200);
            try (PreparedStatement person = c.prepareStatement(
                    "UPDATE persons SET name = ? WHERE id = (SELECT person_id FROM users WHERE id = ?)")) {
                person.setString(1, name); person.setLong(2, id);
                if (person.executeUpdate() != 1) CommandSqlSupport.notFound();
            }
        }
        if (data.has("email")) {
            String email = CommandSqlSupport.requiredText(data, "email", 255).toLowerCase(java.util.Locale.ROOT);
            if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) CommandSqlSupport.invalid();
            sets.add("email = ?"); values.add(email);
        }
        if (data.has("role")) {
            String role = CommandSqlSupport.requiredText(data, "role", 32);
            if (!Set.of("teacher", "student").contains(role)) CommandSqlSupport.invalid();
            sets.add("role_id = (SELECT id FROM roles WHERE name = ?)"); values.add(role);
        }
        if (data.has("is_active")) { sets.add("is_active = ?"); values.add(booleanValue(data, "is_active", false)); }
        if (data.has("password")) {
            String password = CommandSqlSupport.requiredText(data, "password", 1024);
            if (password.length() < 12) CommandSqlSupport.invalid();
            sets.add("password = ?"); values.add(hashSecret(password));
        }
        sets.add("updated_at = ?"); values.add(Timestamp.from(Instant.now())); values.add(id);
        try (PreparedStatement s = c.prepareStatement("UPDATE users SET " + String.join(", ", sets) + " WHERE id = ?")) {
            CommandSqlSupport.bind(s, values);
            if (s.executeUpdate() != 1) CommandSqlSupport.notFound();
        }
        return selectedUser(c, id);
    }

    private String setUserActive(List<String> p, Connection c, boolean active)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 1);
        long id = CommandSqlSupport.id(p.get(0));
        try (PreparedStatement s = c.prepareStatement(
                "UPDATE users SET is_active = ?, updated_at = ? WHERE id = ?")) {
            s.setBoolean(1, active); s.setTimestamp(2, Timestamp.from(Instant.now())); s.setLong(3, id);
            if (s.executeUpdate() != 1) CommandSqlSupport.notFound();
        }
        return selectedUser(c, id);
    }

    private String selectedUser(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT u.id, p.name, u.email, r.name AS role, u.is_active, u.created_at
                FROM users u JOIN persons p ON p.id = u.person_id
                JOIN roles r ON r.id = u.role_id WHERE u.id = ?
                """)) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { r.next(); return "Usuario: " + userLine(r); }
        }
    }

    private String userLine(ResultSet r) throws SQLException {
        return r.getLong("id") + " | " + CommandSqlSupport.safe(r.getString("name"), 255) + " | "
                + CommandSqlSupport.safe(r.getString("email"), 255) + " | " + r.getString("role") + " | "
                + (r.getBoolean("is_active") ? "active" : "inactive") + " | " + r.getTimestamp("created_at");
    }

    private boolean booleanValue(JsonNode d, String key, boolean defaultValue) throws CommandParser.CommandException {
        if (!d.has(key)) return defaultValue;
        JsonNode n = d.get(key);
        if (n.isBoolean()) return n.booleanValue();
        if (n.isInt() && (n.intValue() == 0 || n.intValue() == 1)) return n.intValue() == 1;
        CommandSqlSupport.invalid(); return false;
    }

    private String randomPasswordHash() {
        byte[] secret = new byte[48]; RANDOM.nextBytes(secret);
        return hashSecret(Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
    }

    private String hashSecret(String secret) {
        return org.mindrot.jbcrypt.BCrypt.hashpw(secret, org.mindrot.jbcrypt.BCrypt.gensalt(12));
    }

    private Set<String> union(Set<String> a, Set<String> b) {
        Set<String> result = new HashSet<>(a); result.addAll(b); return result;
    }
}
