package local.inf513.command;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CommandParser {
    private static final Pattern SUBJECT = Pattern.compile(
            "^\\s*([A-Z][A-Z0-9_]{0,31})\\s*(\\[.*])\\s*$",
            Pattern.DOTALL);
    private static final Pattern COMMAND = Pattern.compile(
            "^[A-Z][A-Z0-9_]{0,31}$");
    private final ObjectMapper json = new ObjectMapper();

    public CommandParser() {
        json.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public ParsedCommand parse(String subject) throws CommandException {
        if (subject == null || subject.getBytes(StandardCharsets.UTF_8).length > 2048
                || subject.codePoints().anyMatch(Character::isISOControl)) {
            throw new CommandException("syntax");
        }

        Matcher matcher = SUBJECT.matcher(subject);
        if (!matcher.matches() || !COMMAND.matcher(matcher.group(1)).matches()) {
            throw new CommandException("syntax");
        }
        String command = matcher.group(1);
        if (!List.of("AYUDA", "BUSCAR", "DETALLE", "MISPRODUCTOS",
                "USUARIOS_LISTAR", "USUARIO_CREAR", "USUARIO_ACTUALIZAR", "USUARIO_ACTIVAR",
                "USUARIO_DESACTIVAR", "NOTICIAS_BORRADORES", "NOTICIA_CREAR", "NOTICIA_ACTUALIZAR",
                "NOTICIA_PUBLICAR", "NOTICIAS", "BUSCAR_NOTICIAS", "NOTICIA_DETALLE",
                "PRODUCTO_CREAR", "PRODUCTO_ACTUALIZAR", "CLASIFICACIONES",
                "TIPO_PRODUCTO_CREAR", "TIPO_PRODUCTO_ACTUALIZAR", "LINEA_INVESTIGACION_CREAR",
                "LINEA_INVESTIGACION_ACTUALIZAR", "AREA_TEMATICA_CREAR",
                "AREA_TEMATICA_ACTUALIZAR", "MIS_PROYECTOS", "MIS_EXTENSIONES",
                "PROYECTO_CREAR", "PROYECTO_ACTUALIZAR", "EXTENSION_CREAR", "EXTENSION_ACTUALIZAR",
                "TIPOS_EXTENSION", "TIPO_EXTENSION_CREAR", "TIPO_EXTENSION_ACTUALIZAR",
                "PRODUCTO_ENVIAR_REVISION", "PRODUCTO_HISTORIAL", "PRODUCTO_REVISAR_COLA",
                "PRODUCTO_OBSERVAR", "PRODUCTO_RECHAZAR", "PRODUCTO_RETORNAR_BORRADOR",
                "PRODUCTO_APROBAR", "PRODUCTO_PUBLICAR",
                "ARCHIVOS_PRODUCTO", "ARCHIVO_SUBIR", "ARCHIVO_PRINCIPAL", "ARCHIVO_ARCHIVAR", "ARCHIVO_DESCARGAR",
                "REPORTE", "REPORTE_NEGOCIO", "REPORTE_ACCESO").contains(command)) {
            throw new CommandException("unknown_command");
        }

        try {
            JsonNode parametersNode = json.readTree(matcher.group(2));
            if (parametersNode == null || !parametersNode.isArray()) {
                throw new CommandException("parameters");
            }
            List<String> parameters = new ArrayList<>();
            for (JsonNode node : parametersNode) {
                if (!node.isTextual()) {
                    throw new CommandException("parameters");
                }
                String value = node.textValue();
                int limit = value.stripLeading().startsWith("{") ? 6000 : 512;
                if (value.getBytes(StandardCharsets.UTF_8).length > limit
                        || value.codePoints().anyMatch(Character::isISOControl)) {
                    throw new CommandException("parameters");
                }
                parameters.add(value);
            }
            if (parameters.size() > 6
                    || (List.of("AYUDA", "MISPRODUCTOS", "CLASIFICACIONES", "TIPOS_EXTENSION",
                            "PRODUCTO_REVISAR_COLA", "REPORTE", "REPORTE_NEGOCIO", "REPORTE_ACCESO",
                            "USUARIOS_LISTAR", "NOTICIAS_BORRADORES", "NOTICIAS").contains(command)
                        && !parameters.isEmpty())
                    || (command.equals("DETALLE") && parameters.size() != 1)
                    || (command.equals("BUSCAR") && (parameters.isEmpty() || parameters.size() > 6))) {
                throw new CommandException("parameters");
            }
            return new ParsedCommand(command, List.copyOf(parameters));
        } catch (JsonProcessingException exception) {
            throw new CommandException("syntax");
        }
    }

    public record ParsedCommand(String command, List<String> parameters) {}

    public static final class CommandException extends Exception {
        private final String code;

        public CommandException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
