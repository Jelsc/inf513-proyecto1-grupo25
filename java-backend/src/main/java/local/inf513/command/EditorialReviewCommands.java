package local.inf513.command;

import local.inf513.email.inbound.EnvelopeAuthenticator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * JDBC handler API for CU5 editorial transitions and review history.
 * Call within the caller's command savepoint/transaction.
 */
public final class EditorialReviewCommands {
    public String execute(String command, List<String> parameters, Connection connection,
                          EnvelopeAuthenticator.Actor actor)
            throws SQLException, CommandParser.CommandException {
        return switch (command) {
            case "PRODUCTO_ENVIAR_REVISION" -> submit(parameters, connection, actor);
            case "PRODUCTO_HISTORIAL" -> history(parameters, connection, actor);
            case "PRODUCTO_REVISAR_COLA" -> queue(parameters, connection, actor);
            case "PRODUCTO_OBSERVAR", "PRODUCTO_RECHAZAR" -> review(command, parameters, connection, actor);
            case "PRODUCTO_RETORNAR_BORRADOR" -> returnToDraft(parameters, connection, actor);
            case "PRODUCTO_APROBAR", "PRODUCTO_PUBLICAR" -> approveOrPublish(command, parameters, connection, actor);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String submit(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 1);
        long id = CommandSqlSupport.ownedProduct(p.get(0), c, a, false);
        transition(c, id, a, "draft", "in_review", null, "submitted_at");
        return "Producto enviado a revisión.";
    }

    private String history(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 1);
        long id = CommandSqlSupport.ownedProduct(p.get(0), c, a, false);
        StringBuilder out = new StringBuilder("Historial:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT e.from_status,e.to_status,e.note,e.created_at,u.name
                FROM academic_product_review_events e JOIN users u ON u.id=e.actor_id
                WHERE e.academic_product_id=? ORDER BY e.created_at,e.id
                """)) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.append("\n").append(CommandSqlSupport.safe(r.getString("from_status"), 20))
                        .append(" → ").append(CommandSqlSupport.safe(r.getString("to_status"), 20)).append(" | ")
                        .append(CommandSqlSupport.safe(r.getString("name"), 100)).append(" | ")
                        .append(CommandSqlSupport.safe(r.getString("note"), 500)).append(" | ").append(r.getTimestamp("created_at"));
            }
        }
        return out.toString();
    }

    private String queue(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 0);
        CommandSqlSupport.requireAdministrator(a);
        StringBuilder out = new StringBuilder("Cola de revisión:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT code,title,submitted_at FROM academic_products WHERE status='in_review'
                ORDER BY submitted_at, id LIMIT 50
                """); ResultSet r = s.executeQuery()) {
            while (r.next()) out.append("\n").append(r.getString("code")).append(" | ")
                    .append(CommandSqlSupport.safe(r.getString("title"), 180)).append(" | ").append(r.getTimestamp("submitted_at"));
        }
        return out.toString();
    }

    private String review(String command, List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 2);
        CommandSqlSupport.requireAdministrator(a);
        CommandSqlSupport.requireText(p.get(1), 2000);
        long id = CommandSqlSupport.productId(p.get(0), c);
        transition(c, id, a, "in_review", command.endsWith("OBSERVAR") ? "observed" : "rejected", p.get(1), null);
        return command.endsWith("OBSERVAR") ? "Producto observado." : "Producto rechazado.";
    }

    private String returnToDraft(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 1);
        CommandSqlSupport.requireAdministrator(a);
        long id = CommandSqlSupport.productId(p.get(0), c);
        String from;
        try (PreparedStatement lock = c.prepareStatement(
                "SELECT status FROM academic_products WHERE id=? FOR UPDATE")) {
            lock.setLong(1, id);
            try (ResultSet r = lock.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                from = r.getString("status");
                if (!Set.of("observed", "rejected").contains(from)) {
                    throw new CommandParser.CommandException("invalid_transition");
                }
            }
        }
        try (PreparedStatement update = c.prepareStatement("""
                UPDATE academic_products
                SET status='draft',submitted_at=NULL,approved_at=NULL,published_at=NULL,updated_at=?
                WHERE id=?
                """)) {
            update.setTimestamp(1, Timestamp.from(Instant.now()));
            update.setLong(2, id);
            update.executeUpdate();
        }
        try (PreparedStatement event = c.prepareStatement("""
                INSERT INTO academic_product_review_events
                (academic_product_id,actor_id,from_status,to_status,note,created_at,updated_at)
                VALUES(?,?,?,'draft',NULL,?,?)
                """)) {
            Timestamp now = Timestamp.from(Instant.now());
            event.setLong(1, id);
            event.setLong(2, a.id());
            event.setString(3, from);
            event.setTimestamp(4, now);
            event.setTimestamp(5, now);
            event.executeUpdate();
        }
        return "Producto devuelto a borrador.";
    }

    private String approveOrPublish(String command, List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 1);
        CommandSqlSupport.requireAdministrator(a);
        long id = CommandSqlSupport.productId(p.get(0), c);
        String target = command.endsWith("APROBAR") ? "approved" : "published";
        String from = command.endsWith("APROBAR") ? "in_review" : "approved";
        if (!CommandSqlSupport.hasPrimary(c, id)) throw new CommandParser.CommandException("primary_file_required");
        transition(c, id, a, from, target, null, command.endsWith("APROBAR") ? "approved_at" : "published_at");
        return command.endsWith("APROBAR") ? "Producto aprobado." : "Producto publicado.";
    }

    private void transition(Connection c, long id, EnvelopeAuthenticator.Actor a, String from, String to,
                            String note, String timestampColumn) throws SQLException, CommandParser.CommandException {
        String timestampUpdate = timestampColumn == null ? "" : "," + timestampColumn + "=?";
        try (PreparedStatement lock = c.prepareStatement("SELECT status FROM academic_products WHERE id=? FOR UPDATE")) {
            lock.setLong(1, id);
            try (ResultSet r = lock.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                if (!from.equals(r.getString(1))) throw new CommandParser.CommandException("invalid_transition");
            }
        }
        try (PreparedStatement update = c.prepareStatement("UPDATE academic_products SET status=?,updated_at=? " + timestampUpdate + " WHERE id=?")) {
            update.setString(1, to); update.setTimestamp(2, Timestamp.from(Instant.now()));
            int index = 3;
            if (timestampColumn != null) update.setTimestamp(index++, Timestamp.from(Instant.now()));
            update.setLong(index, id);
            update.executeUpdate();
        }
        try (PreparedStatement event = c.prepareStatement("""
                INSERT INTO academic_product_review_events(academic_product_id,actor_id,from_status,to_status,note,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?)
                """)) {
            event.setLong(1, id); event.setLong(2, a.id()); event.setString(3, from); event.setString(4, to);
            event.setString(5, note); Timestamp now = Timestamp.from(Instant.now());
            event.setTimestamp(6, now); event.setTimestamp(7, now); event.executeUpdate();
        }
    }
}
