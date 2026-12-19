package local.inf513;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Routes authenticated email commands to their CU handler without crossing authorization boundaries. */
final class CommandRouter {
    private static final Set<String> REPORTS = Set.of("REPORTE", "REPORTE_NEGOCIO", "REPORTE_ACCESO");
    private final PublicCommands publicCommands;
    private final AdminCommands adminCommands = new AdminCommands();
    private final NewsCommands newsCommands = new NewsCommands();
    private final AcademicCommands academicCommands = new AcademicCommands();
    private final EditorialCommands editorialCommands = new EditorialCommands();
    private final ReportCommands reports;

    CommandRouter(PublicCommands publicCommands, PublicCommands.ConnectionFactory connections) {
        this.publicCommands = publicCommands;
        this.reports = new ReportCommands(connections);
    }

    String execute(CommandParser.ParsedCommand command, Connection connection,
                   EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        return execute(command, connection, actor, null, false, null, null);
    }

    String execute(CommandParser.ParsedCommand command, Connection connection, EnvelopeAuthenticator.Actor actor,
                   JsonNode attachment, boolean signedLocal, PrivateAttachmentStore store, List<String> storedKeys)
            throws CommandParser.CommandException, SQLException {
        String name = command.command();
        if (Set.of("AYUDA", "BUSCAR", "DETALLE", "MISPRODUCTOS").contains(name)) {
            return publicCommands.execute(command, connection, actor);
        }
        if (Set.of("USUARIOS_LISTAR", "USUARIO_CREAR", "USUARIO_ACTUALIZAR",
                "USUARIO_ACTIVAR", "USUARIO_DESACTIVAR", "NOTICIAS_BORRADORES",
                "NOTICIA_CREAR", "NOTICIA_ACTUALIZAR", "NOTICIA_PUBLICAR").contains(name)) {
            return adminCommands.execute(command, connection, actor);
        }
        if (Set.of("NOTICIAS", "BUSCAR_NOTICIAS", "NOTICIA_DETALLE").contains(name)) {
            return newsCommands.execute(command, connection);
        }
        if (Set.of("PRODUCTO_CREAR", "PRODUCTO_ACTUALIZAR", "CLASIFICACIONES",
                "TIPO_PRODUCTO_CREAR", "TIPO_PRODUCTO_ACTUALIZAR", "LINEA_INVESTIGACION_CREAR",
                "LINEA_INVESTIGACION_ACTUALIZAR", "AREA_TEMATICA_CREAR",
                "AREA_TEMATICA_ACTUALIZAR", "MIS_PROYECTOS", "MIS_EXTENSIONES",
                "PROYECTO_CREAR", "PROYECTO_ACTUALIZAR", "EXTENSION_CREAR", "EXTENSION_ACTUALIZAR",
                "TIPOS_EXTENSION", "TIPO_EXTENSION_CREAR", "TIPO_EXTENSION_ACTUALIZAR").contains(name)) {
            return academicCommands.execute(name, command.parameters(), connection, actor);
        }
        if (Set.of("PRODUCTO_ENVIAR_REVISION", "PRODUCTO_HISTORIAL", "PRODUCTO_REVISAR_COLA",
                "PRODUCTO_OBSERVAR", "PRODUCTO_RECHAZAR", "PRODUCTO_RETORNAR_BORRADOR",
                "PRODUCTO_APROBAR", "PRODUCTO_PUBLICAR",
                "ARCHIVOS_PRODUCTO", "ARCHIVO_SUBIR", "ARCHIVO_PRINCIPAL", "ARCHIVO_ARCHIVAR", "ARCHIVO_DESCARGAR").contains(name)) {
            return editorialCommands.execute(name, command.parameters(), connection, actor, attachment,
                    signedLocal, store, storedKeys);
        }
        if (REPORTS.contains(name)) {
            requireAdministrator(actor);
            return reports.execute(command, connection);
        }
        throw new CommandParser.CommandException("unknown_command");
    }

    private void requireAdministrator(EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException {
        if (actor == null || !"administrator".equals(actor.role())) {
            throw new CommandParser.CommandException("forbidden");
        }
    }
}
