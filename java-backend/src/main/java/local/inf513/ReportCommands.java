package local.inf513;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * JDBC implementation of the signed-administrator CU8 report commands.
 *
 * <p>Callers must authorize an active administrator before invoking this handler.
 * It deliberately has no actor argument so that authorization stays at the
 * command boundary and no identity/PII fields can leak into report output.</p>
 */
final class ReportCommands {
    private final PublicCommands.ConnectionFactory connections;

    ReportCommands(PublicCommands.ConnectionFactory connections) {
        this.connections = connections;
    }

    String execute(CommandParser.ParsedCommand command) throws SQLException, CommandParser.CommandException {
        if (!command.parameters().isEmpty()) {
            throw new CommandParser.CommandException("parameters");
        }
        try (Connection connection = connections.open()) {
            return execute(command, connection);
        }
    }

    String execute(CommandParser.ParsedCommand command, Connection connection)
            throws SQLException, CommandParser.CommandException {
        if (!command.parameters().isEmpty()) {
            throw new CommandParser.CommandException("parameters");
        }
        return switch (command.command()) {
            case "REPORTE" -> quick(connection);
            case "REPORTE_NEGOCIO" -> business(connection);
            case "REPORTE_ACCESO" -> access(connection);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String quick(Connection c) throws SQLException {
        return String.join("\n", "Resumen del repositorio:",
                "Productos: " + scalar(c, "SELECT COUNT(*) FROM academic_products"),
                "Publicados: " + scalar(c, "SELECT COUNT(*) FROM academic_products WHERE status = 'published'"),
                "Proyectos de investigación: " + scalar(c, "SELECT COUNT(*) FROM research_projects"),
                "Registros de extensión: " + scalar(c, "SELECT COUNT(*) FROM extension_records"));
    }

    private String business(Connection c) throws SQLException {
        List<String> lines = new ArrayList<>(List.of("Reporte de negocio (agregado):",
                "Productos: " + scalar(c, "SELECT COUNT(*) FROM academic_products"),
                "Publicados: " + scalar(c, "SELECT COUNT(*) FROM academic_products WHERE status = 'published'"),
                "Proyectos de investigación: " + scalar(c, "SELECT COUNT(*) FROM research_projects"),
                "Registros de extensión: " + scalar(c, "SELECT COUNT(*) FROM extension_records"),
                "Por estado:"));
        appendGroups(c, lines, "SELECT status, COUNT(*) AS total FROM academic_products GROUP BY status ORDER BY status LIMIT 20",
                "status", 40);
        lines.add("Por tipo (máximo 20):");
        appendGroups(c, lines, """
                SELECT t.name AS label, COUNT(*) AS total FROM academic_products p
                JOIN product_types t ON t.id = p.product_type_id
                GROUP BY t.name ORDER BY t.name LIMIT 20
                """, "label", 80);
        lines.add("Por año (máximo 30):");
        appendGroups(c, lines, """
                SELECT CAST(production_year AS VARCHAR) AS label, COUNT(*) AS total
                FROM academic_products GROUP BY production_year
                ORDER BY production_year DESC LIMIT 30
                """, "label", 10);
        return bounded(lines);
    }

    private String access(Connection c) throws SQLException {
        List<String> lines = new ArrayList<>(List.of(
                "Reporte de acceso (agregado; sin PII ni direcciones IP):",
                "Inicios aceptados: " + scalar(c, "SELECT COALESCE(SUM(count), 0) FROM repository_metrics WHERE metric_key = 'login:accepted'"),
                "Inicios fallidos: " + scalar(c, "SELECT COALESCE(SUM(count), 0) FROM repository_metrics WHERE metric_key = 'login:failed'"),
                "Visitas por página (máximo 20):"));
        appendMetricCounts(c, lines, "page:%", 20, 60);
        for (String[] metric : new String[][]{{"product-view:%", "Más vistos"},
                {"product-download:%", "Más descargados"}}) {
            lines.add(metric[1] + " (máximo 10):");
            try (PreparedStatement statement = c.prepareStatement("""
                    SELECT p.code, p.title,
                      COALESCE(v.count, 0) AS views, COALESCE(d.count, 0) AS downloads
                    FROM academic_products p
                    LEFT JOIN repository_metrics v ON v.metric_key = ('product-view:' || p.code)
                    LEFT JOIN repository_metrics d ON d.metric_key = ('product-download:' || p.code)
                    WHERE p.status = 'published' AND
                    """ + ("product-view:%".equals(metric[0]) ? "COALESCE(v.count, 0) > 0" : "COALESCE(d.count, 0) > 0")
                    + " ORDER BY " + ("product-view:%".equals(metric[0]) ? "views" : "downloads")
                    + " DESC, p.code ASC LIMIT 10")) {
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        lines.add(clean(rows.getString("code"), 32) + " | "
                                + clean(rows.getString("title"), 100) + " | visitas "
                                + rows.getLong("views") + " | descargas " + rows.getLong("downloads"));
                    }
                }
            }
        }
        return bounded(lines);
    }

    private void appendGroups(Connection c, List<String> lines, String sql, String label, int limit)
            throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql); ResultSet rows = statement.executeQuery()) {
            while (rows.next()) lines.add(clean(rows.getString(label), limit) + " | " + rows.getLong("total"));
        }
    }

    private void appendMetricCounts(Connection c, List<String> lines, String pattern, int rowsLimit, int textLimit)
            throws SQLException {
        try (PreparedStatement statement = c.prepareStatement("""
                SELECT metric_key, count FROM repository_metrics
                WHERE metric_key LIKE ? ORDER BY metric_key LIMIT ?
                """)) {
            statement.setString(1, pattern);
            statement.setInt(2, rowsLimit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) lines.add(clean(rows.getString(1).substring("page:".length()), textLimit)
                        + " | " + rows.getLong(2));
            }
        }
    }

    private long scalar(Connection c, String sql) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql); ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private String bounded(List<String> lines) {
        String result = String.join("\n", lines);
        if (result.length() <= 18000) return result;
        return result.substring(0, 18000);
    }

    private String clean(String value, int limit) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\p{Cntrl}]", " ");
        return safe.length() <= limit ? safe : safe.substring(0, limit);
    }
}
