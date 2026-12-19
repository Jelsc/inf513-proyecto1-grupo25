package local.inf513.command;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.db.ConnectionFactory;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import local.inf513.storage.PrivateAttachmentStore;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/** Routes authenticated email commands to their CU handler without crossing authorization boundaries. */
public final class CommandRouter {
    private static final Set<String> REPORTS = Set.of("REPORTE", "REPORTE_NEGOCIO", "REPORTE_ACCESO");
    private final PublicCommands publicCommands;
    private final UserAdminCommands userAdminCommands = new UserAdminCommands();
    private final NewsAdminCommands newsAdminCommands = new NewsAdminCommands();
    private final NewsCommands newsCommands = new NewsCommands();
    private final AcademicCommands academicCommands = new AcademicCommands();
    private final EditorialReviewCommands editorialReviewCommands = new EditorialReviewCommands();
    private final ProductFileCommands productFileCommands = new ProductFileCommands();
    private final ReportCommands reports;

    public CommandRouter(PublicCommands publicCommands, ConnectionFactory connections) {
        this.publicCommands = publicCommands;
        this.reports = new ReportCommands(connections);
    }

    public String execute(CommandParser.ParsedCommand command, Connection connection,
                          EnvelopeAuthenticator.Actor actor)
            throws CommandParser.CommandException, SQLException {
        return execute(command, connection, actor, null, false, null, null);
    }

    public String execute(CommandParser.ParsedCommand command, Connection connection,
                          EnvelopeAuthenticator.Actor actor, JsonNode attachment, boolean signedLocal,
                          PrivateAttachmentStore store, List<String> storedKeys)
            throws CommandParser.CommandException, SQLException {
        String name = command.command();
        if (Set.of("AYUDA", "BUSCAR", "DETALLE", "MISPRODUCTOS").contains(name)) {
            return publicCommands.execute(command, connection, actor);
        }
        if (Set.of("USUARIOS_LISTAR", "USUARIO_CREAR", "USUARIO_ACTUALIZAR",
                "USUARIO_ACTIVAR", "USUARIO_DESACTIVAR").contains(name)) {
            return userAdminCommands.execute(command, connection, actor);
        }
        if (Set.of("NOTICIAS_BORRADORES", "NOTICIA_CREAR", "NOTICIA_ACTUALIZAR",
                "NOTICIA_PUBLICAR").contains(name)) {
            return newsAdminCommands.execute(command, connection, actor);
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
                "PRODUCTO_APROBAR", "PRODUCTO_PUBLICAR").contains(name)) {
            return editorialReviewCommands.execute(name, command.parameters(), connection, actor);
        }
        if (Set.of("ARCHIVOS_PRODUCTO", "ARCHIVO_SUBIR", "ARCHIVO_PRINCIPAL",
                "ARCHIVO_ARCHIVAR", "ARCHIVO_DESCARGAR").contains(name)) {
            return productFileCommands.execute(name, command.parameters(), connection, actor, attachment,
                    signedLocal, store, storedKeys);
        }
        if (REPORTS.contains(name)) {
            CommandSqlSupport.requireAdministrator(actor);
            return reports.execute(command, connection);
        }
        throw new CommandParser.CommandException("unknown_command");
    }
}
