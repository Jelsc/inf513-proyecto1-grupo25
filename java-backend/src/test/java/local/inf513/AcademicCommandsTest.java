package local.inf513;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
                                + "\"authors\":[\"A\"],\"career_unit\":\"U\",\"production_year\":2026,"
                                + "\"summary\":\"S\",\"keywords\":[],\"owner_id\":1}"),
                        noDatabase(), teacher));
        assertEquals("parameters", error.code());
    }

    private Connection noDatabase() {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    throw new SQLException("Database must not be accessed by this test");
                });
    }
}
