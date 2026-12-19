package local.inf513;

import local.inf513.command.CommandParser;
import local.inf513.command.ReportCommands;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReportCommandsTest {
    private JdbcDataSource source;
    private ReportCommands reports;

    @BeforeEach
    void setUp() throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:reports;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        reports = new ReportCommands(source::getConnection);
        try (Connection c = source.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP ALL OBJECTS");
            s.execute("CREATE TABLE academic_products (id BIGINT PRIMARY KEY, code VARCHAR(30), title VARCHAR(255), production_year SMALLINT, status VARCHAR(20), product_type_id BIGINT)");
            s.execute("CREATE TABLE product_types (id BIGINT PRIMARY KEY, name VARCHAR(200))");
            s.execute("CREATE TABLE research_projects (id BIGINT PRIMARY KEY)");
            s.execute("CREATE TABLE extension_records (id BIGINT PRIMARY KEY)");
            s.execute("CREATE TABLE repository_metrics (metric_key VARCHAR(180) PRIMARY KEY, count BIGINT)");
            s.execute("CREATE TABLE repository_metric_events (id VARCHAR(36) PRIMARY KEY, event_type VARCHAR(32), metric_key VARCHAR(180), outcome VARCHAR(24), user_id BIGINT, source_ip VARCHAR(255))");
            s.execute("INSERT INTO product_types VALUES (1, 'Research')");
            s.execute("INSERT INTO academic_products VALUES (1, 'AP-AAAAAAAAAAAAAAAAAAAAAAAAAA', 'Visible title', 2025, 'published', 1), (2, 'AP-BBBBBBBBBBBBBBBBBBBBBBBBBB', 'Private draft title', 2024, 'draft', 1)");
            s.execute("INSERT INTO research_projects VALUES (1)");
            s.execute("INSERT INTO extension_records VALUES (1), (2)");
            s.execute("INSERT INTO repository_metrics VALUES ('login:accepted', 7), ('login:failed', 2), ('page:portal', 13), ('product-view:AP-AAAAAAAAAAAAAAAAAAAAAAAAAA', 9), ('product-download:AP-AAAAAAAAAAAAAAAAAAAAAAAAAA', 4), ('product-view:AP-BBBBBBBBBBBBBBBBBBBBBBBBBB', 100)");
            s.execute("INSERT INTO repository_metric_events VALUES ('1', 'login', 'login:accepted', 'accepted', 99, '192.0.2.1')");
        }
    }

    @Test
    void reportsQuickTotals() throws Exception {
        String result = reports.execute(command("REPORTE"), source.getConnection());
        assertTrue(result.contains("Productos: 2"));
        assertTrue(result.contains("Publicados: 1"));
        assertTrue(result.contains("Proyectos de investigación: 1"));
        assertTrue(result.contains("Registros de extensión: 2"));
    }

    @Test
    void reportsBoundedBusinessAndPublicProductAccessAggregatesWithoutPii() throws Exception {
        String business = reports.execute(command("REPORTE_NEGOCIO"), source.getConnection());
        assertTrue(business.contains("draft | 1"));
        assertTrue(business.contains("Research | 2"));
        assertTrue(business.length() <= 18000);

        String access = reports.execute(command("REPORTE_ACCESO"), source.getConnection());
        assertTrue(access.contains("Inicios aceptados: 7"));
        assertTrue(access.contains("portal | 13"));
        assertTrue(access.contains("Visible title | visitas 9 | descargas 4"));
        assertFalse(access.contains("Private draft"));
        assertFalse(access.contains("192.0.2.1"));
        assertFalse(access.contains("user_id"));
        assertTrue(access.length() <= 18000);
    }

    @Test
    void reportCommandsRequireNoParametersAndRejectUnknownCommands() throws Exception {
        assertThrows(CommandParser.CommandException.class, () -> reports.execute(
                new CommandParser.ParsedCommand("REPORTE", List.of("extra")), source.getConnection()));
        assertThrows(CommandParser.CommandException.class, () -> reports.execute(
                new CommandParser.ParsedCommand("OTHER", List.of()), source.getConnection()));
    }

    private CommandParser.ParsedCommand command(String name) {
        return new CommandParser.ParsedCommand(name, List.of());
    }
}
