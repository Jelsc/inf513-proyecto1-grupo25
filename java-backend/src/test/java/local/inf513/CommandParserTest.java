package local.inf513;

import local.inf513.command.CommandParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandParserTest {
    private final CommandParser parser = new CommandParser();

    @Test
    void parsesHelpAndUtf8SearchParameters() throws Exception {
        assertEquals(new CommandParser.ParsedCommand("AYUDA", List.of()),
                parser.parse(" AYUDA[] "));
        assertEquals(new CommandParser.ParsedCommand("BUSCAR", List.of("Economía y \"docencia\"", "2")),
                parser.parse("BUSCAR[\"Economía y \\\"docencia\\\"\",\"2\"]"));
        assertEquals(new CommandParser.ParsedCommand("DETALLE", List.of("AP-AAAAAAAAAAAAAAAAAAAAAAAAAA")),
                parser.parse("DETALLE[\"AP-AAAAAAAAAAAAAAAAAAAAAAAAAA\"]"));
        assertEquals(new CommandParser.ParsedCommand("MISPRODUCTOS", List.of()),
                parser.parse("MISPRODUCTOS[]"));
        assertEquals(new CommandParser.ParsedCommand("PRODUCTO_RETORNAR_BORRADOR",
                        List.of("AP-AAAAAAAAAAAAAAAAAAAAAAAAAA")),
                parser.parse("PRODUCTO_RETORNAR_BORRADOR[\"AP-AAAAAAAAAAAAAAAAAAAAAAAAAA\"]"));
    }

    @Test
    void rejectsNonAllowlistedOrMalformedCommands() {
        for (String subject : List.of(
                "buscar[\"x\"]", "LISPER[]", "AYUDA[\"extra\"]", "BUSCAR[]",
                "DETALLE[]", "DETALLE[\"AP-AAAAAAAAAAAAAAAAAAAAAAAAAA\",\"otro\"]",
                "MISPRODUCTOS[\"extra\"]",
                "BUSCAR[1]", "BUSCAR[\"x\",]", "BUSCAR[\"x\"] trailing",
                "BUSCAR[\"\\n\"]", "BUSCAR[\"x\"]\nBcc: bad@example.invalid")) {
            assertThrows(CommandParser.CommandException.class, () -> parser.parse(subject), subject);
        }
    }

    @Test
    void enforcesSubjectAndParameterByteBounds() {
        assertThrows(CommandParser.CommandException.class,
                () -> parser.parse("BUSCAR[\"" + "é".repeat(257) + "\"]"));
        assertThrows(CommandParser.CommandException.class,
                () -> parser.parse("A".repeat(2049)));
        assertThrows(CommandParser.CommandException.class,
                () -> parser.parse("BUSCAR[\"x\",\"1\",\"2\",\"3\",\"4\",\"5\",\"6\"]"));
    }
}
