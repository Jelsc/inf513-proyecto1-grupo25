package local.inf513;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;

/**
 * JDBC handler API for CU5/CU7. The email dispatcher must call this with its
 * authenticated actor and current transaction; see EMAIL_COMMANDS.md.
 */
final class EditorialCommands {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ADMIN = Set.of("administrator");
    private static final Set<String> ACADEMIC = Set.of("administrator", "teacher", "student");

    String execute(String command, List<String> parameters, Connection connection,
                   EnvelopeAuthenticator.Actor actor) throws SQLException, CommandParser.CommandException {
        return execute(command, parameters, connection, actor, null, false, null, null);
    }

    String execute(String command, List<String> parameters, Connection connection,
                   EnvelopeAuthenticator.Actor actor, JsonNode attachment, boolean signedLocal,
                   PrivateAttachmentStore store, List<String> storedKeys)
            throws SQLException, CommandParser.CommandException {
        return switch (command) {
            case "PRODUCTO_ENVIAR_REVISION" -> submit(parameters, connection, actor);
            case "PRODUCTO_HISTORIAL" -> history(parameters, connection, actor);
            case "PRODUCTO_REVISAR_COLA" -> queue(parameters, connection, actor);
            case "PRODUCTO_OBSERVAR", "PRODUCTO_RECHAZAR" -> review(command, parameters, connection, actor);
            case "PRODUCTO_RETORNAR_BORRADOR" -> returnToDraft(parameters, connection, actor);
            case "PRODUCTO_APROBAR", "PRODUCTO_PUBLICAR" -> approveOrPublish(command, parameters, connection, actor);
            case "ARCHIVOS_PRODUCTO" -> files(parameters, connection, actor);
            case "ARCHIVO_PRINCIPAL" -> setPrimary(parameters, connection, actor);
            case "ARCHIVO_ARCHIVAR" -> archive(parameters, connection, actor);
            case "ARCHIVO_DESCARGAR" -> downloadRequest(parameters, connection);
            case "ARCHIVO_SUBIR" -> upload(parameters, connection, actor, attachment, signedLocal, store, storedKeys);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String submit(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 1);
        long id = ownedProduct(p.get(0), c, a, false);
        transition(c, id, a, "draft", "in_review", null, "submitted_at");
        return "Producto enviado a revisión.";
    }

    private String history(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 1);
        long id = ownedProduct(p.get(0), c, a, false);
        StringBuilder out = new StringBuilder("Historial:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT e.from_status,e.to_status,e.note,e.created_at,u.name
                FROM academic_product_review_events e JOIN users u ON u.id=e.actor_id
                WHERE e.academic_product_id=? ORDER BY e.created_at,e.id
                """)) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.append("\n").append(safe(r.getString("from_status"), 20))
                        .append(" → ").append(safe(r.getString("to_status"), 20)).append(" | ")
                        .append(safe(r.getString("name"), 100)).append(" | ")
                        .append(safe(r.getString("note"), 500)).append(" | ").append(r.getTimestamp("created_at"));
            }
        }
        return out.toString();
    }

    private String queue(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 0); requireRole(a, ADMIN);
        StringBuilder out = new StringBuilder("Cola de revisión:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT code,title,submitted_at FROM academic_products WHERE status='in_review'
                ORDER BY submitted_at, id LIMIT 50
                """); ResultSet r = s.executeQuery()) {
            while (r.next()) out.append("\n").append(r.getString("code")).append(" | ")
                    .append(safe(r.getString("title"), 180)).append(" | ").append(r.getTimestamp("submitted_at"));
        }
        return out.toString();
    }

    private String review(String command, List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 2); requireRole(a, ADMIN); requireText(p.get(1), 2000);
        long id = productId(p.get(0), c);
        transition(c, id, a, "in_review", command.endsWith("OBSERVAR") ? "observed" : "rejected", p.get(1), null);
        return command.endsWith("OBSERVAR") ? "Producto observado." : "Producto rechazado.";
    }

    private String returnToDraft(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 1);
        requireRole(a, ADMIN);
        long id = productId(p.get(0), c);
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
        requireCount(p, 1); requireRole(a, ADMIN);
        long id = productId(p.get(0), c);
        String target = command.endsWith("APROBAR") ? "approved" : "published";
        String from = command.endsWith("APROBAR") ? "in_review" : "approved";
        if (!hasPrimary(c, id)) throw new CommandParser.CommandException("primary_file_required");
        transition(c, id, a, from, target, null, command.endsWith("APROBAR") ? "approved_at" : "published_at");
        return command.endsWith("APROBAR") ? "Producto aprobado." : "Producto publicado.";
    }

    private String files(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 1); long product = ownedProduct(p.get(0), c, a, false);
        StringBuilder out = new StringBuilder("Archivos:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT id,original_name,mime_type,extension,size_bytes,version,is_primary,is_active,created_at
                FROM academic_product_files WHERE academic_product_id=? ORDER BY version DESC LIMIT 50
                """)) {
            s.setLong(1, product);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.append("\n").append(r.getLong("id")).append(" | ")
                        .append(safe(r.getString("original_name"), 255)).append(" | ")
                        .append(r.getString("mime_type")).append(" | ").append(r.getString("extension"))
                        .append(" | ").append(r.getLong("size_bytes")).append(" bytes | v")
                        .append(r.getInt("version")).append(" | primary=").append(r.getBoolean("is_primary"))
                        .append(" | active=").append(r.getBoolean("is_active"));
            }
        }
        return out.toString();
    }

    private String setPrimary(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 2); long product = ownedProduct(p.get(0), c, a, true);
        long file = positiveId(p.get(1));
        try (PreparedStatement verify = c.prepareStatement("""
                SELECT 1 FROM academic_product_files
                WHERE id=? AND academic_product_id=? AND is_active=TRUE
                """)) {
            verify.setLong(1, file); verify.setLong(2, product);
            try (ResultSet result = verify.executeQuery()) {
                if (!result.next()) throw new CommandParser.CommandException("not_found");
            }
        }
        try (PreparedStatement update = c.prepareStatement("UPDATE academic_product_files SET is_primary=FALSE WHERE academic_product_id=?")) {
            update.setLong(1, product); update.executeUpdate();
        }
        try (PreparedStatement update = c.prepareStatement("""
                UPDATE academic_product_files SET is_primary=TRUE WHERE id=? AND academic_product_id=? AND is_active=TRUE
                """)) {
            update.setLong(1, file); update.setLong(2, product);
            if (update.executeUpdate() != 1) throw new CommandParser.CommandException("not_found");
        }
        return "Archivo principal actualizado.";
    }

    private String archive(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 2); long product = ownedProduct(p.get(0), c, a, true);
        long file = positiveId(p.get(1));
        try (PreparedStatement update = c.prepareStatement("""
                UPDATE academic_product_files SET is_active=FALSE,is_primary=FALSE,archived_by_id=?,archived_at=?,updated_at=?
                WHERE id=? AND academic_product_id=? AND is_active=TRUE
                """)) {
            update.setLong(1, a.id()); Timestamp now = Timestamp.from(Instant.now());
            update.setTimestamp(2, now); update.setTimestamp(3, now); update.setLong(4, file); update.setLong(5, product);
            if (update.executeUpdate() != 1) throw new CommandParser.CommandException("not_found");
        }
        return "Archivo archivado.";
    }

    /** Adds a metadata-only relation to the existing outbox row inside the caller's transaction. */
    private String downloadRequest(List<String> p, Connection c) throws SQLException, CommandParser.CommandException {
        requireCount(p, 1);
        long fileId = downloadablePrimaryFileId(c, p.get(0));
        // No path, URL, or bytes are returned to the requester.
        return "Solicitud registrada en el outbox (referencia de archivo " + fileId + ").";
    }

    private String upload(List<String> p, Connection c, EnvelopeAuthenticator.Actor actor, JsonNode source,
                          boolean signedLocal, PrivateAttachmentStore store, List<String> storedKeys)
            throws SQLException, CommandParser.CommandException {
        requireCount(p, 2);
        if (!signedLocal || store == null || source == null || !Set.of("true", "false").contains(p.get(1))
                || actor == null || !ACADEMIC.contains(actor.role())) throw new CommandParser.CommandException("attachments");
        JsonNode nameNode = source.path("filename"), mimeNode = source.path("mime_type"), contentNode = source.path("content_base64");
        if (!nameNode.isTextual() || !mimeNode.isTextual() || !contentNode.isTextual())
            throw new CommandParser.CommandException("attachments");
        String filename = nameNode.textValue();
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        byte[] bytes;
        try { bytes = java.util.Base64.getDecoder().decode(contentNode.textValue()); }
        catch (IllegalArgumentException e) { throw new CommandParser.CommandException("attachments"); }
        if (!filename.matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,250}\\.(pdf|doc|docx)")
                || filename.contains("..") || filename.length() > 255
                || !PrivateAttachmentStore.matchesContent(extension, mimeNode.textValue(), bytes))
            throw new CommandParser.CommandException("attachments");
        long productId = ownedProduct(p.get(0), c, actor, true);
        try (PreparedStatement lock = c.prepareStatement("SELECT id FROM academic_products WHERE id=? FOR UPDATE")) {
            lock.setLong(1, productId);
            try (ResultSet ignored = lock.executeQuery()) { if (!ignored.next()) throw new CommandParser.CommandException("not_found"); }
        }
        boolean makePrimary = p.get(1).equals("true") || !hasPrimary(c, productId);
        String path;
        try { path = store.store(extension, bytes); }
        catch (java.io.IOException e) { throw new CommandParser.CommandException("storage_unavailable"); }
        storedKeys.add(path);
        long fileId;
        String digest = PrivateAttachmentStore.sha256(bytes);
        try (PreparedStatement insert = c.prepareStatement("""
                INSERT INTO academic_product_files
                (academic_product_id,uploaded_by_id,disk,path,original_name,mime_type,extension,size_bytes,sha256,
                 version,is_primary,is_active,created_at,updated_at)
                SELECT ?, ?, 'academic_private', ?, ?, ?, ?, ?, ?,
                 COALESCE((SELECT MAX(version)+1 FROM academic_product_files WHERE academic_product_id=?),1),
                 ?, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                """, new String[]{"id"})) {
            insert.setLong(1, productId); insert.setLong(2, actor.id()); insert.setString(3, path);
            insert.setString(4, filename); insert.setString(5, mimeNode.textValue()); insert.setString(6, extension);
            insert.setLong(7, bytes.length); insert.setString(8, digest); insert.setLong(9, productId);
            insert.setBoolean(10, makePrimary);
            insert.executeUpdate();
            try (ResultSet row = insert.getGeneratedKeys()) {
                if (!row.next()) throw new SQLException("file identity missing");
                fileId = row.getLong(1);
            }
        } catch (SQLException e) {
            throw e;
        }
        if (makePrimary) {
            try (PreparedStatement update = c.prepareStatement("UPDATE academic_product_files SET is_primary=FALSE WHERE academic_product_id=? AND id<>?")) {
                update.setLong(1, productId); update.setLong(2, fileId); update.executeUpdate();
            }
            try (PreparedStatement update = c.prepareStatement("UPDATE academic_product_files SET is_primary=TRUE WHERE id=?")) {
                update.setLong(1, fileId); update.executeUpdate();
            }
        }
        return "Archivo guardado: " + fileId + " | " + filename + " | " + bytes.length + " bytes.";
    }

    long downloadablePrimaryFileId(Connection c, String code)
            throws SQLException, CommandParser.CommandException {
        long product = productId(code, c);
        try (PreparedStatement s = c.prepareStatement("""
                SELECT f.id
                FROM academic_products p JOIN academic_product_files f ON f.academic_product_id=p.id
                WHERE p.id=? AND p.status='published' AND p.published_at IS NOT NULL
                  AND f.is_active=TRUE AND f.is_primary=TRUE
                  AND f.id=(SELECT f2.id FROM academic_product_files f2
                    WHERE f2.academic_product_id=p.id AND f2.is_active=TRUE AND f2.is_primary=TRUE
                    ORDER BY f2.version DESC,f2.id DESC LIMIT 1)
                """)) {
            s.setLong(1, product);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                return r.getLong(1);
            }
        }
    }

    static void attachDownloadReference(Connection c, UUID outboxId, long fileId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO email_outbox_attachments
                (outbox_id,academic_product_file_id,filename,mime_type,size_bytes,sha256)
                SELECT ?,f.id,f.original_name,f.mime_type,f.size_bytes,f.sha256
                FROM academic_product_files f JOIN academic_products p ON p.id=f.academic_product_id
                WHERE f.id=? AND f.is_active=TRUE AND f.is_primary=TRUE AND p.status='published'
                """)) {
            s.setObject(1, outboxId); s.setLong(2, fileId);
            if (s.executeUpdate() != 1) throw new SQLException("download reference is no longer active");
        }
    }

    /** Validates the signed-local attachment shape before a storage adapter accepts bytes. */
    static UploadAttachment validateUploadAttachment(boolean signedLocal, boolean localEnvironment,
                                                     List<UploadAttachment> attachments)
            throws CommandParser.CommandException {
        if (!signedLocal || !localEnvironment || attachments == null || attachments.size() != 1) {
            throw new CommandParser.CommandException("attachments");
        }
        UploadAttachment file = attachments.get(0);
        if (file == null || file.filename() == null || file.mimeType() == null || file.bytes() == null
                || file.bytes().length == 0 || file.bytes().length > 5 * 1024 * 1024
                || file.filename().length() > 255
                || !file.filename().matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,250}\\.(pdf|doc|docx)")
                || file.filename().contains("..")
                || file.mimeType().contains("/") == false
                || !Set.of("application/pdf", "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    .contains(file.mimeType())) {
            throw new CommandParser.CommandException("attachments");
        }
        String extension = file.filename().substring(file.filename().lastIndexOf('.') + 1).toLowerCase();
        String expected = switch (extension) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> "";
        };
        if (!expected.equals(file.mimeType())) throw new CommandParser.CommandException("attachments");
        return file;
    }

    record UploadAttachment(String filename, String mimeType, byte[] bytes) {}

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

    private long ownedProduct(String code, Connection c, EnvelopeAuthenticator.Actor a, boolean editable)
            throws SQLException, CommandParser.CommandException {
        requireRole(a, ACADEMIC);
        try (PreparedStatement s = c.prepareStatement("SELECT id,owner_id,status FROM academic_products WHERE code=?")) {
            s.setString(1, code);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found");
                if (!ADMIN.contains(a.role()) && r.getLong("owner_id") != a.id())
                    throw new CommandParser.CommandException("forbidden");
                if (editable && !Set.of("draft", "observed").contains(r.getString("status")))
                    throw new CommandParser.CommandException("invalid_state");
                return r.getLong("id");
            }
        }
    }

    private long productId(String code, Connection c) throws SQLException, CommandParser.CommandException {
        if (code == null || !code.matches("AP-[A-Za-z0-9-]{1,28}")) throw new CommandParser.CommandException("parameters");
        try (PreparedStatement s = c.prepareStatement("SELECT id FROM academic_products WHERE code=?")) {
            s.setString(1, code); try (ResultSet r = s.executeQuery()) {
                if (!r.next()) throw new CommandParser.CommandException("not_found"); return r.getLong(1);
            }
        }
    }
    private boolean hasPrimary(Connection c, long id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT 1 FROM academic_product_files WHERE academic_product_id=? AND is_active=TRUE AND is_primary=TRUE")) {
            s.setLong(1, id); try (ResultSet r = s.executeQuery()) { return r.next(); }
        }
    }
    private void requireRole(EnvelopeAuthenticator.Actor a, Set<String> roles) throws CommandParser.CommandException {
        if (a == null || !roles.contains(a.role())) throw new CommandParser.CommandException("forbidden");
    }
    private void requireCount(List<String> p, int n) throws CommandParser.CommandException {
        if (p.size() != n) throw new CommandParser.CommandException("parameters");
    }
    private long positiveId(String value) throws CommandParser.CommandException {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) throw new CommandParser.CommandException("parameters");
        try { return Long.parseLong(value); } catch (NumberFormatException e) { throw new CommandParser.CommandException("parameters"); }
    }
    private void requireText(String value, int max) throws CommandParser.CommandException {
        if (value == null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > max
                || value.codePoints().anyMatch(Character::isISOControl)) throw new CommandParser.CommandException("parameters");
    }
    private String safe(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() > max ? clean.substring(0, max) : clean;
    }
}
