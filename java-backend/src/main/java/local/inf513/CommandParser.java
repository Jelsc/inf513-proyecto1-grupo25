package local.inf513;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CommandParser {
    private static final Pattern SUBJECT = Pattern.compile(
            "^\\s*([A-Z][A-Z0-9_]{0,31})\\s*(\\[.*])\\s*$",
            Pattern.DOTALL);
    private static final Pattern COMMAND = Pattern.compile(
            "^[A-Z][A-Z0-9_]{0,31}$");
    private final ObjectMapper json = new ObjectMapper();

    CommandParser() {
        json.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    ParsedCommand parse(String subject) throws CommandException {
        if (subject == null || subject.getBytes(StandardCharsets.UTF_8).length > 2048
                || subject.codePoints().anyMatch(Character::isISOControl)) {
            throw new CommandException("syntax");
        }

        Matcher matcher = SUBJECT.matcher(subject);
        if (!matcher.matches() || !COMMAND.matcher(matcher.group(1)).matches()) {
            throw new CommandException("syntax");
        }
        String command = matcher.group(1);
        if (!List.of("AYUDA", "BUSCAR", "DETALLE", "MISPRODUCTOS").contains(command)) {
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
            if ((List.of("AYUDA", "MISPRODUCTOS").contains(command) && !parameters.isEmpty())
                    || (command.equals("DETALLE") && parameters.size() != 1)
                    || (command.equals("BUSCAR") && (parameters.isEmpty() || parameters.size() > 6))) {
                throw new CommandException("parameters");
            }
            return new ParsedCommand(command, List.copyOf(parameters));
        } catch (JsonProcessingException exception) {
            throw new CommandException("syntax");
        }
    }

    record ParsedCommand(String command, List<String> parameters) {}

    static final class CommandException extends Exception {
        private final String code;

        CommandException(String code) {
            super(code);
            this.code = code;
        }

        String code() {
            return code;
        }
    }
}
