package local.inf513;

import local.inf513.command.CommandParser;
import local.inf513.command.CommandRouter;
import local.inf513.command.PublicCommands;
import local.inf513.db.ConnectionFactory;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import static org.junit.jupiter.api.Assertions.*;

class CommandRouterTest {
    private final CommandParser parser = new CommandParser();
    private final ConnectionFactory connections = () -> null;
    private final CommandRouter router = new CommandRouter(new PublicCommands(connections), connections);

    @Test
    void publicHelpRoutesWithoutAuthentication() throws Exception {
        String result = router.execute(parser.parse("AYUDA[]"), null, null);
        assertTrue(result.contains("BUSCAR"));
    }

    @Test
    void adminAndReportCommandsRequireSignedAdministratorActor() throws Exception {
        var admin = parser.parse("USUARIOS_LISTAR[]");
        var report = parser.parse("REPORTE[]");
        assertEquals("forbidden", assertThrows(CommandParser.CommandException.class,
                () -> router.execute(admin, null, null)).code());
        assertEquals("forbidden", assertThrows(CommandParser.CommandException.class,
                () -> router.execute(report, null,
                        new EnvelopeAuthenticator.Actor(2L, "teacher", "nonce"))).code());
        assertEquals("forbidden", assertThrows(CommandParser.CommandException.class,
                () -> router.execute(admin, null,
                        new EnvelopeAuthenticator.Actor(2L, "teacher", "nonce"))).code());
    }

    @Test
    void parserRejectsUnregisteredCommandsBeforeRouting() {
        assertEquals("unknown_command", assertThrows(CommandParser.CommandException.class,
                () -> parser.parse("DELETE_ALL[]")).code());
    }

    @Test
    void returningRejectedProductsToDraftIsAdministratorOnly() throws Exception {
        var command = parser.parse("PRODUCTO_RETORNAR_BORRADOR[\"AP-AAAAAAAAAAAAAAAAAAAAAAAAAA\"]");
        assertEquals("forbidden", assertThrows(CommandParser.CommandException.class,
                () -> router.execute(command, null,
                        new EnvelopeAuthenticator.Actor(2L, "teacher", "nonce"))).code());
    }
}
