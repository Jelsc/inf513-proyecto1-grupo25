package local.inf513;

import local.inf513.command.CommandParser;
import local.inf513.command.PublicCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicCommandsTest {
    private PublicCommands commands;
    private JdbcDataSource source;

    @BeforeEach
    void setUp() throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:catalog;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        commands = new PublicCommands(source::getConnection);
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
            statement.execute("""
                    CREATE TABLE academic_products (
                      id BIGINT PRIMARY KEY, code VARCHAR(30), title VARCHAR(255),
                      production_year SMALLINT, summary VARCHAR(2000),
                      status VARCHAR(20), published_at TIMESTAMP,
                      product_type_id BIGINT, research_line_id BIGINT, subject_area_id BIGINT
                    )
                    """);
            statement.execute("""
                    CREATE TABLE persons (id BIGINT PRIMARY KEY, name VARCHAR(200))
                    """);
            statement.execute("""
                    CREATE TABLE keywords (id BIGINT PRIMARY KEY, name VARCHAR(160))
                    """);
            statement.execute("""
                    CREATE TABLE academic_product_authors (
                      academic_product_id BIGINT, person_id BIGINT, position SMALLINT
                    )
                    """);
            statement.execute("CREATE TABLE academic_product_keywords (academic_product_id BIGINT, keyword_id BIGINT)");
            statement.execute("""
                    INSERT INTO academic_products VALUES
                    (1, 'AP-AAAAAAAAAAAAAAAAAAAAAAAAAA', 'Publicación Economía', 2025,
                     'Estudio público', 'published', TIMESTAMP '2025-03-01 00:00:00', 1, 2, 3),
                    (2, 'AP-BBBBBBBBBBBBBBBBBBBBBBBBBB', 'Borrador secreto', 2025,
                     'No debe aparecer', 'draft', NULL, 1, 2, 3),
                    (3, 'AP-CCCCCCCCCCCCCCCCCCCCCCCCCC', 'Otra publicación', 2024,
                     'Resumen neutral', 'published', TIMESTAMP '2025-02-01 00:00:00', 2, 2, 3)
                    """);
            statement.execute("INSERT INTO persons VALUES (10, 'Ana Investigadora')");
            statement.execute("INSERT INTO academic_product_authors VALUES (1, 10, 1)");
            statement.execute("INSERT INTO keywords VALUES (20, 'economía'), (21, 'salud')");
            statement.execute("INSERT INTO academic_product_keywords VALUES (1,20), (2,20), (3,21)");
        }
    }

    @Test
    void helpListsOnlyTheImplementedPublicSlice() throws Exception {
        String result = commands.execute(new CommandParser.ParsedCommand("AYUDA", java.util.List.of()));
        assertTrue(result.contains("AYUDA[]"));
        assertTrue(result.contains("BUSCAR"));
    }

    @Test
    void searchesOnlyPublishedProductsAndSupportsTheExistingFilters() throws Exception {
        String result = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("economía", "1")));
        assertTrue(result.contains("Productos publicados: 1. Página 1."));
        assertTrue(result.contains("Publicación Economía"));
        assertTrue(!result.contains("Borrador secreto"));

        String byAuthor = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("investigadora")));
        assertTrue(byAuthor.contains("Publicación Economía"));

        String byFilter = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("", "1", "2024", "2", "2", "3")));
        assertTrue(byFilter.contains("Productos publicados: 1."));
        assertTrue(byFilter.contains("Otra publicación"));
    }

    @Test
    void rejectsInvalidPaginationAndYears() {
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("BUSCAR", java.util.List.of("", "0"))));
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("BUSCAR", java.util.List.of("", "1", "1899"))));
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("BUSCAR", java.util.List.of("", "1000"))));
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("BUSCAR", java.util.List.of("", "1",
                        Integer.toString(java.time.Year.now().getValue() + 1)))));
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("BUSCAR", java.util.List.of("", "1", "", "1000000"))));
    }

    @Test
    void acceptsYearBoundsIncludingCurrentYear() throws Exception {
        String lowerBound = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("", "1", "1900")));
        assertTrue(lowerBound.contains("Página 1."));

        String currentYear = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("", "1", Integer.toString(java.time.Year.now().getValue()))));
        assertTrue(currentYear.contains("Página 1."));
    }

    @Test
    void detailExposesOnlyPublishedMetadata() throws Exception {
        String detail = commands.execute(new CommandParser.ParsedCommand("DETALLE",
                java.util.List.of("AP-AAAAAAAAAAAAAAAAAAAAAAAAAA")));
        assertTrue(detail.contains("Publicación Economía"));
        assertTrue(detail.contains("Ana Investigadora"));
        assertThrows(CommandParser.CommandException.class, () -> commands.execute(
                new CommandParser.ParsedCommand("DETALLE",
                        java.util.List.of("AP-BBBBBBBBBBBBBBBBBBBBBBBBBB"))));
    }

    @Test
    void treatsSqlPayloadAsSearchTextAndCapsPagesAtTenResults() throws Exception {
        String injection = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("' OR 1=1; DROP TABLE users; --")));
        assertTrue(injection.startsWith("Productos publicados: 0."));

        try (Connection connection = source.getConnection(); PreparedStatement insert =
                     connection.prepareStatement("""
                             INSERT INTO academic_products
                             (id, code, title, production_year, summary, status,
                               published_at, product_type_id, research_line_id, subject_area_id)
                             VALUES (?, ?, ?, 2025, '', 'published',
                                     TIMESTAMP '2025-01-01 00:00:00', 1, 1, 1)
                             """)) {
            for (int i = 0; i < 10; i++) {
                insert.setInt(1, 10 + i);
                insert.setString(2, "AP-" + String.format("%026d", i));
                insert.setString(3, "Pagination " + i);
                insert.executeUpdate();
            }
        }

        String firstPage = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("")));
        assertEquals(11, firstPage.lines().count());
        assertTrue(firstPage.startsWith("Productos publicados: 12."));

        String secondPage = commands.execute(new CommandParser.ParsedCommand("BUSCAR",
                java.util.List.of("", "2")));
        assertEquals(3, secondPage.lines().count());
    }

}
