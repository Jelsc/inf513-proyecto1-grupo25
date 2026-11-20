package local.inf513;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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
 * Independently dispatchable CU1/CU2 administrator command handler.
 * Call within the caller's command savepoint/transaction.
 */
final class AdminCommands {
    private static final Set<String> ACCOUNT_FIELDS = Set.of("name", "email", "role", "is_active");
    private static final Set<String> NEWS_FIELDS = Set.of("title", "summary", "body");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final ObjectMapper json = new ObjectMapper();

    String execute(CommandParser.ParsedCommand command, Connection connection,
                   EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        requireAdministrator(actor);
        List<String> p = command.parameters();
        return switch (command.command()) {
            case "USUARIOS_LISTAR" -> listUsers(connection);
            case "USUARIO_CREAR" -> createUser(p, connection);
            case "USUARIO_ACTUALIZAR" -> updateUser(p, connection);
            case "USUARIO_ACTIVAR" -> setUserActive(p, connection, true);
            case "USUARIO_DESACTIVAR" -> setUserActive(p, connection, false);
            case "NOTICIAS_BORRADORES" -> listDrafts(connection);
            case "NOTICIA_CREAR" -> createNews(p, connection);
            case "NOTICIA_ACTUALIZAR" -> updateNews(p, connection);
            case "NOTICIA_PUBLICAR" -> publishNews(p, connection);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private void requireAdministrator(EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException {
        if (actor == null || !"administrator".equals(actor.role())) {
            throw new CommandParser.CommandException("forbidden");
        }
    }

    private String listUsers(Connection c) throws SQLException {
        List<String> lines = new ArrayList<>();
        lines.add("Usuarios (máximo 20):");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT id, name, email, role, is_active, created_at
                FROM users ORDER BY name LIMIT 20
                """); ResultSet r = s.executeQuery()) {
            while (r.next()) lines.add(userLine(r));
        }
        return String.join("\n", lines);
    }

    private String createUser(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 1);
        JsonNode data = object(p.get(0), ACCOUNT_FIELDS);
        String name = requiredText(data, "name", 255);
        String email = requiredText(data, "email", 255).toLowerCase(java.util.Locale.ROOT);
        if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) invalid();
        String role = requiredText(data, "role", 32);
        if (!Set.of("teacher", "student").contains(role)) invalid();
        boolean active = booleanValue(data, "is_active", true);
        String password = randomPasswordHash();
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO users (name, email, password, role, is_active, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            s.setString(1, name); s.setString(2, email); s.setString(3, password);
            s.setString(4, role); s.setBoolean(5, active); s.setTimestamp(6, now); s.setTimestamp(7, now);
            s.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) invalid();
            throw e;
        }
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id, name, email, role, is_active, created_at FROM users WHERE email = ?")) {
            s.setString(1, email);
            try (ResultSet r = s.executeQuery()) {
                r.next();
                return "Usuario creado: " + userLine(r);
            }
        }
    }

    private String updateUser(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 2);
        long id = id(p.get(0));
        JsonNode data = object(p.get(1), union(ACCOUNT_FIELDS, Set.of("password")));
        if (data.size() == 0) invalid();
        List<String> sets = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (data.has("name")) addText(data, "name", 255, sets, values);
        if (data.has("email")) {
            String email = requiredText(data, "email", 255).toLowerCase(java.util.Locale.ROOT);
            if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) invalid();
            sets.add("email = ?"); values.add(email);
        }
        if (data.has("role")) {
            String role = requiredText(data, "role", 32);
            if (!Set.of("teacher", "student").contains(role)) invalid();
            sets.add("role = ?"); values.add(role);
        }
        if (data.has("is_active")) { sets.add("is_active = ?"); values.add(booleanValue(data, "is_active", false)); }
        if (data.has("password")) {
            String password = requiredText(data, "password", 1024);
            if (password.length() < 12) invalid();
            sets.add("password = ?"); values.add(hashSecret(password));
        }
        sets.add("updated_at = ?"); values.add(Timestamp.from(Instant.now())); values.add(id);
        try (PreparedStatement s = c.prepareStatement("UPDATE users SET " + String.join(", ", sets) + " WHERE id = ?")) {
            bind(s, values);
            if (s.executeUpdate() != 1) notFound();
        }
        return selectedUser(c, id);
    }

    private String setUserActive(List<String> p, Connection c, boolean active)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 1);
        long id = id(p.get(0));
        try (PreparedStatement s = c.prepareStatement(
                "UPDATE users SET is_active = ?, updated_at = ? WHERE id = ?")) {
            s.setBoolean(1, active); s.setTimestamp(2, Timestamp.from(Instant.now())); s.setLong(3, id);
            if (s.executeUpdate() != 1) notFound();
        }
        return selectedUser(c, id);
    }

    private String listDrafts(Connection c) throws SQLException {
        List<String> lines = new ArrayList<>();
        lines.add("Borradores de noticias (máximo 10):");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT id, title, slug, summary, status, published_at
                FROM news WHERE status = 'draft' ORDER BY updated_at DESC LIMIT 10
                """); ResultSet r = s.executeQuery()) {
            while (r.next()) lines.add(newsLine(r, false));
        }
        return String.join("\n", lines);
    }

    private String createNews(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 1);
        JsonNode d = object(p.get(0), NEWS_FIELDS);
        String title = requiredText(d, "title", 180);
        String summary = requiredText(d, "summary", 300);
        String body = requiredText(d, "body", 50000);
        String slug = uniqueSlug(c, slug(title), null);
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO news (title, slug, summary, body, status, published_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'draft', NULL, ?, ?)
                """)) {
            s.setString(1, title); s.setString(2, slug); s.setString(3, summary); s.setString(4, body);
            s.setTimestamp(5, now); s.setTimestamp(6, now); s.executeUpdate();
        }
        return "Noticia creada como borrador: " + slug;
    }

    private String updateNews(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 2);
        long id = id(p.get(0));
        JsonNode d = object(p.get(1), NEWS_FIELDS);
        if (d.size() == 0) invalid();
        List<String> sets = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (d.has("title")) {
            String title = requiredText(d, "title", 180);
            sets.add("title = ?"); values.add(title);
            sets.add("slug = ?"); values.add(uniqueSlug(c, slug(title), id));
        }
        if (d.has("summary")) addText(d, "summary", 300, sets, values);
        if (d.has("body")) addText(d, "body", 50000, sets, values);
        sets.add("updated_at = ?"); values.add(Timestamp.from(Instant.now())); values.add(id);
        try (PreparedStatement s = c.prepareStatement("UPDATE news SET " + String.join(", ", sets) + " WHERE id = ?")) {
            bind(s, values);
            if (s.executeUpdate() != 1) notFound();
        }
        return selectedNews(c, id);
    }

    private String publishNews(List<String> p, Connection c)
            throws CommandParser.CommandException, SQLException {
        requireCount(p, 1);
        long id = id(p.get(0));
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement s = c.prepareStatement("""
                UPDATE news SET status = 'published', published_at = ?, updated_at = ?
                WHERE id = ? AND status <> 'published'
                """)) {
            s.setTimestamp(1, now); s.setTimestamp(2, now); s.setLong(3, id);
            if (s.executeUpdate() == 0 && !exists(c, "news", id)) notFound();
        }
        return selectedNews(c, id);
    }

    private boolean exists(Connection c, String table, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM " + table + " WHERE id = ?")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { return r.next(); }
        }
    }
    private String selectedUser(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id, name, email, role, is_active, created_at FROM users WHERE id = ?")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { r.next(); return "Usuario: " + userLine(r); }
        }
    }
    private String selectedNews(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id, title, slug, summary, status, published_at FROM news WHERE id = ?")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { r.next(); return newsLine(r, true); }
        }
    }
    private String userLine(ResultSet r) throws SQLException {
        return r.getLong("id") + " | " + safe(r.getString("name"), 255) + " | "
                + safe(r.getString("email"), 255) + " | " + r.getString("role") + " | "
                + (r.getBoolean("is_active") ? "active" : "inactive") + " | " + r.getTimestamp("created_at");
    }
    private String newsLine(ResultSet r, boolean withSummary) throws SQLException {
        return r.getLong("id") + " | " + safe(r.getString("title"), 180) + " | " + r.getString("slug")
                + (withSummary ? " | " + safe(r.getString("summary"), 300) : "")
                + " | " + r.getString("status") + " | " + r.getTimestamp("published_at");
    }
    private String uniqueSlug(Connection c, String base, Long ignore) throws SQLException {
        String value = base;
        for (int n = 2; ; n++) {
            try (PreparedStatement s = c.prepareStatement(
                    "SELECT 1 FROM news WHERE slug = ? AND (? IS NULL OR id <> ?)")) {
                s.setString(1, value);
                if (ignore == null) { s.setNull(2, java.sql.Types.BIGINT); s.setNull(3, java.sql.Types.BIGINT); }
                else { s.setLong(2, ignore); s.setLong(3, ignore); }
                try (ResultSet r = s.executeQuery()) { if (!r.next()) return value; }
            }
            value = base + "-" + n;
        }
    }
    private String slug(String title) {
        String s = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return s.isEmpty() ? "noticia" : s;
    }
    private JsonNode object(String raw, Set<String> allowed) throws CommandParser.CommandException {
        try {
            JsonNode n = json.readTree(raw);
            if (n == null || !n.isObject()) invalid();
            Set<String> names = new HashSet<>();
            n.fieldNames().forEachRemaining(names::add);
            if (!allowed.containsAll(names)) invalid();
            return n;
        } catch (java.io.IOException e) { invalid(); return null; }
    }
    private String requiredText(JsonNode d, String key, int max) throws CommandParser.CommandException {
        JsonNode n = d.get(key);
        if (n == null || !n.isTextual() || n.textValue().isBlank() || n.textValue().length() > max) invalid();
        return n.textValue().strip();
    }
    private boolean booleanValue(JsonNode d, String key, boolean defaultValue) throws CommandParser.CommandException {
        if (!d.has(key)) return defaultValue;
        JsonNode n = d.get(key);
        if (n.isBoolean()) return n.booleanValue();
        if (n.isInt() && (n.intValue() == 0 || n.intValue() == 1)) return n.intValue() == 1;
        invalid(); return false;
    }
    private void addText(JsonNode d, String key, int max, List<String> sets, List<Object> values)
            throws CommandParser.CommandException {
        sets.add(key + " = ?"); values.add(requiredText(d, key, max));
    }
    private void requireCount(List<String> p, int count) throws CommandParser.CommandException {
        if (p.size() != count) invalid();
    }
    private long id(String value) throws CommandParser.CommandException {
        try { long id = Long.parseLong(value); if (id > 0) return id; } catch (NumberFormatException ignored) {}
        invalid(); return 0;
    }
    private void bind(PreparedStatement s, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if (value instanceof Timestamp t) s.setTimestamp(i + 1, t);
            else if (value instanceof Boolean b) s.setBoolean(i + 1, b);
            else s.setString(i + 1, value.toString());
        }
    }
    private String randomPasswordHash() {
        byte[] secret = new byte[48]; RANDOM.nextBytes(secret);
        return hashSecret(Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
    }
    private String hashSecret(String secret) {
        return org.mindrot.jbcrypt.BCrypt.hashpw(secret, org.mindrot.jbcrypt.BCrypt.gensalt(12));
    }
    private String safe(String value, int max) {
        String clean = value.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
    private Set<String> union(Set<String> a, Set<String> b) {
        Set<String> result = new HashSet<>(a); result.addAll(b); return result;
    }
    private void invalid() throws CommandParser.CommandException { throw new CommandParser.CommandException("parameters"); }
    private void notFound() throws CommandParser.CommandException { throw new CommandParser.CommandException("not_found"); }
}
