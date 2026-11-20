package local.inf513;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;

final class PublicCommands {
    private final ConnectionFactory connections;

    PublicCommands(ConnectionFactory connections) {
        this.connections = connections;
    }

    String execute(CommandParser.ParsedCommand command) throws CommandParser.CommandException, SQLException {
        try (Connection connection = connections.open()) {
            return execute(command, connection);
        }
    }

    String execute(CommandParser.ParsedCommand command, Connection connection)
            throws CommandParser.CommandException, SQLException {
        return execute(command, connection, null);
    }

    String execute(CommandParser.ParsedCommand command, Connection connection,
                   EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        return switch (command.command()) {
            case "AYUDA" -> help();
            case "BUSCAR" -> search(command.parameters(), connection);
            case "DETALLE" -> detail(command.parameters(), connection);
            case "MISPRODUCTOS" -> ownProducts(connection, actor);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String help() {
        return String.join("\n",
                "AYUDA[] — público — ayuda",
                "BUSCAR[\"texto\",\"página\",\"año\",\"tipo\",\"línea\",\"área\"] — público — CU3/CU6; publicados",
                "DETALLE[\"código\"] — público — CU3/CU7; metadatos publicados",
                "MISPRODUCTOS[] — administrador/docente/estudiante firmado — CU3; propios",
                "Búsqueda pública limitada a productos publicados; 10 resultados por página.");
    }

    private String ownProducts(Connection connection, EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        if (actor == null || !java.util.Set.of("administrator", "teacher", "student").contains(actor.role())) {
            throw new CommandParser.CommandException("forbidden");
        }
        List<String> lines = new ArrayList<>();
        lines.add("Mis productos (máximo 10):");
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT code, title, status FROM academic_products
                WHERE owner_id = ? ORDER BY updated_at DESC, id DESC LIMIT 10
                """)) {
            statement.setLong(1, actor.id());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    lines.add(rows.getString("code") + " | "
                            + safeText(rows.getString("title"), 180) + " | "
                            + rows.getString("status"));
                }
            }
        }
        return String.join("\n", lines);
    }

    private String detail(List<String> parameters, Connection connection)
            throws CommandParser.CommandException, SQLException {
        String code = parameters.get(0);
        if (!code.matches("AP-[A-Za-z0-9-]{1,28}")) {
            throw new CommandParser.CommandException("parameters");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT p.code, p.title, p.production_year, p.summary,
                       COALESCE(STRING_AGG(a.name, ', ' ORDER BY a.name), '') AS authors
                FROM academic_products p
                LEFT JOIN academic_product_authors pa ON pa.academic_product_id = p.id
                LEFT JOIN academic_authors a ON a.id = pa.academic_author_id
                WHERE p.code = ? AND p.status = 'published'
                GROUP BY p.id, p.code, p.title, p.production_year, p.summary
                """)) {
            statement.setString(1, code);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    throw new CommandParser.CommandException("not_found");
                }
                return String.join("\n",
                        "Código: " + row.getString("code"),
                        "Título: " + safeText(row.getString("title"), 200),
                        "Año: " + row.getInt("production_year"),
                        "Autores: " + safeText(row.getString("authors"), 500),
                        "Resumen: " + safeText(row.getString("summary"), 1200));
            }
        }
    }

    private String search(List<String> parameters, Connection connection)
            throws CommandParser.CommandException, SQLException {
        String pageText = parameters.size() > 1 ? parameters.get(1) : "1";
        if (!pageText.matches("[1-9][0-9]{0,2}")) {
            throw new CommandParser.CommandException("parameters");
        }
        int page = Integer.parseInt(pageText);
        List<Object> filters = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE p.status = 'published'");

        String text = parameters.get(0).strip();
        if (!text.isEmpty()) {
            where.append("""
                     AND (LOWER(p.title) LIKE ? OR LOWER(p.code) LIKE ?
                     OR LOWER(p.summary) LIKE ? OR LOWER(CAST(p.keywords AS TEXT)) LIKE ?
                     OR EXISTS (SELECT 1 FROM academic_product_authors pa
                       JOIN academic_authors a ON a.id = pa.academic_author_id
                       WHERE pa.academic_product_id = p.id AND LOWER(a.name) LIKE ?))
                    """);
            String term = "%" + text.toLowerCase(java.util.Locale.ROOT) + "%";
            for (int i = 0; i < 5; i++) {
                filters.add(term);
            }
        }

        String[] columns = {"production_year", "product_type_id", "research_line_id", "subject_area_id"};
        for (int i = 2; i < parameters.size(); i++) {
            String filter = parameters.get(i);
            if (filter.isEmpty()) {
                continue;
            }
            if (!filter.matches("[1-9][0-9]{0,5}")) {
                throw new CommandParser.CommandException("parameters");
            }
            int value = Integer.parseInt(filter);
            if (i == 2 && (value < 1900 || value > Year.now().getValue())) {
                throw new CommandParser.CommandException("parameters");
            }
            where.append(" AND p.").append(columns[i - 2]).append(" = ?");
            filters.add(value);
        }

        long total;
        try (PreparedStatement count = connection.prepareStatement(
                "SELECT COUNT(*) FROM academic_products p" + where)) {
            bind(count, filters);
            try (ResultSet rows = count.executeQuery()) {
                rows.next();
                total = rows.getLong(1);
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add("Productos publicados: " + total + ". Página " + page + ".");
        String query = "SELECT p.code, p.title, p.production_year FROM academic_products p"
                + where + " ORDER BY p.published_at DESC, p.code LIMIT 10 OFFSET ?";
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            bind(statement, filters);
            statement.setInt(filters.size() + 1, (page - 1) * 10);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    lines.add(rows.getString("code") + " | "
                            + safeText(rows.getString("title"), 200) + " | "
                            + rows.getInt("production_year"));
                }
            }
        }
        return String.join("\n", lines);
    }

    private void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if (value instanceof Integer number) {
                statement.setInt(i + 1, number);
            } else {
                statement.setString(i + 1, value.toString());
            }
        }
    }

    private String safeText(String value, int limit) {
        String clean = value.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() <= limit ? clean : clean.substring(0, limit);
    }

    @FunctionalInterface
    interface ConnectionFactory {
        Connection open() throws SQLException;
    }
}
