package local.inf513;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Public CU2 news read handler. It never returns unpublished rows or article bodies. */
final class NewsCommands {
    String execute(CommandParser.ParsedCommand command, Connection connection)
            throws CommandParser.CommandException, SQLException {
        return switch (command.command()) {
            case "NOTICIAS" -> list(List.of(), connection);
            case "BUSCAR_NOTICIAS" -> list(command.parameters(), connection);
            case "NOTICIA_DETALLE" -> detail(command.parameters(), connection);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String list(List<String> parameters, Connection c)
            throws CommandParser.CommandException, SQLException {
        if (parameters.size() > 1) throw new CommandParser.CommandException("parameters");
        String text = parameters.isEmpty() ? "" : parameters.get(0).strip();
        if (text.length() > 120) throw new CommandParser.CommandException("parameters");
        List<String> lines = new ArrayList<>();
        lines.add("Noticias publicadas (máximo 10):");
        String sql = """
                SELECT title, slug, summary FROM news
                WHERE status = 'published'
                  AND (? = '' OR LOWER(title) LIKE ? OR LOWER(summary) LIKE ? OR LOWER(body) LIKE ?)
                ORDER BY published_at DESC, id DESC LIMIT 10
                """;
        try (PreparedStatement s = c.prepareStatement(sql)) {
            String term = "%" + text.toLowerCase(java.util.Locale.ROOT) + "%";
            s.setString(1, text); s.setString(2, term); s.setString(3, term); s.setString(4, term);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) lines.add(safe(r.getString("title"), 180) + " | "
                        + r.getString("slug") + " | " + safe(r.getString("summary"), 300));
            }
        }
        return String.join("\n", lines);
    }

    private String detail(List<String> parameters, Connection c)
            throws CommandParser.CommandException, SQLException {
        if (parameters.size() != 1 || !parameters.get(0).matches("[a-z0-9]+(?:-[a-z0-9]+)*")) {
            throw new CommandParser.CommandException("parameters");
        }
        try (PreparedStatement s = c.prepareStatement("""
                SELECT title, summary, published_at FROM news
                WHERE slug = ? AND status = 'published'
                """)) {
            s.setString(1, parameters.get(0));
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                return String.join("\n",
                        "Título: " + safe(r.getString("title"), 180),
                        "Resumen: " + safe(r.getString("summary"), 300),
                        "Publicado: " + r.getTimestamp("published_at"));
            }
        }
    }

    private String safe(String value, int max) {
        String clean = value.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
