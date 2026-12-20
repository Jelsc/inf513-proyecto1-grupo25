package local.inf513.command;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.email.inbound.EnvelopeAuthenticator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Independently dispatchable CU2 administrator news-management handler.
 * Call within the caller's command savepoint/transaction.
 */
public final class NewsAdminCommands {
    private static final Set<String> NEWS_FIELDS = Set.of("title", "summary", "body");

    public String execute(CommandParser.ParsedCommand command, Connection connection,
                          EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireAdministrator(actor);
        List<String> p = command.parameters();
        return switch (command.command()) {
            case "NOTICIAS_BORRADORES" -> listDrafts(connection);
            case "NOTICIA_CREAR" -> createNews(p, connection, actor);
            case "NOTICIA_ACTUALIZAR" -> updateNews(p, connection, actor);
            case "NOTICIA_PUBLICAR" -> publishNews(p, connection, actor);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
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

    private String createNews(List<String> p, Connection c, EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 1);
        JsonNode d = CommandSqlSupport.object(p.get(0), NEWS_FIELDS);
        String title = CommandSqlSupport.requiredText(d, "title", 180);
        String summary = CommandSqlSupport.requiredText(d, "summary", 300);
        String body = CommandSqlSupport.requiredText(d, "body", 50000);
        String slug = uniqueSlug(c, slug(title), null);
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO news (created_by_id, title, slug, summary, body, status, published_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'draft', NULL, ?, ?)
                """)) {
            s.setLong(1, actor.id()); s.setString(2, title); s.setString(3, slug);
            s.setString(4, summary); s.setString(5, body);
            s.setTimestamp(6, now); s.setTimestamp(7, now); s.executeUpdate();
        }
        return "Noticia creada como borrador: " + slug;
    }

    private String updateNews(List<String> p, Connection c, EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 2);
        long id = CommandSqlSupport.id(p.get(0));
        JsonNode d = CommandSqlSupport.object(p.get(1), NEWS_FIELDS);
        if (d.size() == 0) CommandSqlSupport.invalid();
        List<String> sets = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (d.has("title")) {
            String title = CommandSqlSupport.requiredText(d, "title", 180);
            sets.add("title = ?"); values.add(title);
            sets.add("slug = ?"); values.add(uniqueSlug(c, slug(title), id));
        }
        if (d.has("summary")) CommandSqlSupport.addText(d, "summary", 300, sets, values);
        if (d.has("body")) CommandSqlSupport.addText(d, "body", 50000, sets, values);
        sets.add("updated_by_id = ?"); values.add(actor.id());
        sets.add("updated_at = ?"); values.add(Timestamp.from(Instant.now())); values.add(id);
        try (PreparedStatement s = c.prepareStatement("UPDATE news SET " + String.join(", ", sets) + " WHERE id = ?")) {
            CommandSqlSupport.bind(s, values);
            if (s.executeUpdate() != 1) CommandSqlSupport.notFound();
        }
        return selectedNews(c, id);
    }

    private String publishNews(List<String> p, Connection c, EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        CommandSqlSupport.requireCount(p, 1);
        long id = CommandSqlSupport.id(p.get(0));
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement s = c.prepareStatement("""
                UPDATE news SET status = 'published', published_at = ?, published_by_id = ?,
                                updated_by_id = ?, updated_at = ?
                WHERE id = ? AND status <> 'published'
                """)) {
            s.setTimestamp(1, now); s.setLong(2, actor.id()); s.setLong(3, actor.id());
            s.setTimestamp(4, now); s.setLong(5, id);
            if (s.executeUpdate() == 0 && !exists(c, id)) CommandSqlSupport.notFound();
        }
        return selectedNews(c, id);
    }

    private boolean exists(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM news WHERE id = ?")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { return r.next(); }
        }
    }

    private String selectedNews(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "SELECT id, title, slug, summary, status, published_at FROM news WHERE id = ?")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { r.next(); return newsLine(r, true); }
        }
    }

    private String newsLine(ResultSet r, boolean withSummary) throws SQLException {
        return r.getLong("id") + " | " + CommandSqlSupport.safe(r.getString("title"), 180) + " | " + r.getString("slug")
                + (withSummary ? " | " + CommandSqlSupport.safe(r.getString("summary"), 300) : "")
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
}
