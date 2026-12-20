package local.inf513;

import local.inf513.command.AcademicCommands;
import local.inf513.command.CommandParser;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.h2.jdbcx.JdbcDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcademicCommandsTest {
    private final AcademicCommands commands = new AcademicCommands();

    @Test
    void requiresAnAuthenticatedAcademicRoleBeforeAccessingTheDatabase() {
        CommandParser.CommandException error = assertThrows(CommandParser.CommandException.class,
                () -> commands.execute("MIS_PROYECTOS", List.of(), null, null));
        assertEquals("forbidden", error.code());
    }

    @Test
    void blocksTaxonomyAdministrationForNonAdministrators() {
        EnvelopeAuthenticator.Actor teacher = new EnvelopeAuthenticator.Actor(4, "teacher", null);
        CommandParser.CommandException error = assertThrows(CommandParser.CommandException.class,
                () -> commands.execute("TIPO_PRODUCTO_CREAR", List.of("{\"name\":\"Test\",\"group\":\"research\"}"),
                        noDatabase(), teacher));
        assertEquals("forbidden", error.code());
    }

    @Test
    void rejectsUnknownMutationFieldsBeforeDatabaseWork() {
        EnvelopeAuthenticator.Actor teacher = new EnvelopeAuthenticator.Actor(4, "teacher", null);
        CommandParser.CommandException error = assertThrows(CommandParser.CommandException.class,
                () -> commands.execute("PRODUCTO_CREAR",
                        List.of("{\"title\":\"T\",\"product_type_id\":1,\"research_line_id\":1,\"subject_area_id\":1,"
                                + "\"authors\":[\"A\"],\"academic_unit_id\":1,\"production_year\":2026,"
                                + "\"summary\":\"S\",\"keywords\":[],\"owner_id\":1}"),
                        noDatabase(), teacher));
        assertEquals("parameters", error.code());
    }

    @Test
    void partialProjectAndExtensionDateUpdatesValidateTheMergedRange() throws Exception {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:academic-dates;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection(); var statement = c.createStatement()) {
            statement.execute("""
                    CREATE TABLE research_projects(id BIGINT PRIMARY KEY,owner_id BIGINT,
                    start_date DATE,end_date DATE,title VARCHAR(255),updated_at TIMESTAMP)
                    """);
            statement.execute("""
                    CREATE TABLE extension_records(id BIGINT PRIMARY KEY,owner_id BIGINT,
                    start_date DATE,end_date DATE,title VARCHAR(255),updated_at TIMESTAMP)
                    """);
            statement.execute("""
                    INSERT INTO research_projects VALUES(1,4,DATE '2026-01-10',DATE '2026-02-10','Project',NULL)
                    """);
            statement.execute("""
                    INSERT INTO extension_records VALUES(2,4,DATE '2026-03-10',DATE '2026-04-10','Extension',NULL)
                    """);
            EnvelopeAuthenticator.Actor owner = new EnvelopeAuthenticator.Actor(4, "teacher", "nonce");
            assertEquals("parameters", assertThrows(CommandParser.CommandException.class,
                    () -> commands.execute("PROYECTO_ACTUALIZAR",
                            List.of("1", "{\"end_date\":\"2026-01-09\"}"), c, owner)).code());
            assertEquals("parameters", assertThrows(CommandParser.CommandException.class,
                    () -> commands.execute("PROYECTO_ACTUALIZAR",
                            List.of("1", "{\"start_date\":\"2026-02-11\"}"), c, owner)).code());
            assertEquals("parameters", assertThrows(CommandParser.CommandException.class,
                    () -> commands.execute("EXTENSION_ACTUALIZAR",
                            List.of("2", "{\"end_date\":\"2026-03-09\"}"), c, owner)).code());
            assertEquals("parameters", assertThrows(CommandParser.CommandException.class,
                    () -> commands.execute("EXTENSION_ACTUALIZAR",
                            List.of("2", "{\"start_date\":\"2026-04-11\"}"), c, owner)).code());

            commands.execute("PROYECTO_ACTUALIZAR", List.of("1", "{\"end_date\":\"2026-02-20\"}"), c, owner);
            commands.execute("EXTENSION_ACTUALIZAR", List.of("2", "{\"start_date\":\"2026-03-01\"}"), c, owner);
            var rows = statement.executeQuery("""
                    SELECT start_date,end_date FROM research_projects WHERE id=1
                    """);
            assertTrue(rows.next());
            assertEquals(java.sql.Date.valueOf("2026-01-10"), rows.getDate(1));
            assertEquals(java.sql.Date.valueOf("2026-02-20"), rows.getDate(2));
            rows = statement.executeQuery("SELECT start_date,end_date FROM extension_records WHERE id=2");
            assertTrue(rows.next());
            assertEquals(java.sql.Date.valueOf("2026-03-01"), rows.getDate(1));
            assertEquals(java.sql.Date.valueOf("2026-04-10"), rows.getDate(2));
        }
    }

    private Connection noDatabase() {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    throw new SQLException("Database must not be accessed by this test");
                });
    }
}
