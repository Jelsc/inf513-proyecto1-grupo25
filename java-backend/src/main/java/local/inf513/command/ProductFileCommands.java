package local.inf513.command;

import com.fasterxml.jackson.databind.JsonNode;
import local.inf513.email.inbound.EnvelopeAuthenticator;
import local.inf513.storage.PrivateAttachmentStore;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * JDBC handler API for CU7 product files, uploads, primary selection,
 * archival, download references, and attachment validation.
 */
public final class ProductFileCommands {
    public String execute(String command, List<String> parameters, Connection connection,
                          EnvelopeAuthenticator.Actor actor) throws SQLException, CommandParser.CommandException {
        return execute(command, parameters, connection, actor, null, false, null, null);
    }

    public String execute(String command, List<String> parameters, Connection connection,
                          EnvelopeAuthenticator.Actor actor, JsonNode attachment, boolean signedLocal,
                          PrivateAttachmentStore store, List<String> storedKeys)
            throws SQLException, CommandParser.CommandException {
        return switch (command) {
            case "ARCHIVOS_PRODUCTO" -> files(parameters, connection, actor);
            case "ARCHIVO_PRINCIPAL" -> setPrimary(parameters, connection, actor);
            case "ARCHIVO_ARCHIVAR" -> archive(parameters, connection, actor);
            case "ARCHIVO_DESCARGAR" -> downloadRequest(parameters, connection);
            case "ARCHIVO_SUBIR" -> upload(parameters, connection, actor, attachment, signedLocal, store, storedKeys);
            default -> throw new CommandParser.CommandException("unknown_command");
        };
    }

    private String files(List<String> p, Connection c, EnvelopeAuthenticator.Actor a)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 1);
        long product = CommandSqlSupport.ownedProduct(p.get(0), c, a, false);
        StringBuilder out = new StringBuilder("Archivos:");
        try (PreparedStatement s = c.prepareStatement("""
                SELECT id,original_name,mime_type,extension,size_bytes,version,is_primary,is_active,created_at
                FROM academic_product_files WHERE academic_product_id=? ORDER BY version DESC LIMIT 50
                """)) {
            s.setLong(1, product);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.append("\n").append(r.getLong("id")).append(" | ")
                        .append(CommandSqlSupport.safe(r.getString("original_name"), 255)).append(" | ")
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
        CommandSqlSupport.requireCount(p, 2);
        long product = CommandSqlSupport.ownedProduct(p.get(0), c, a, true);
        long file = CommandSqlSupport.positiveId(p.get(1));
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
        CommandSqlSupport.requireCount(p, 2);
        long product = CommandSqlSupport.ownedProduct(p.get(0), c, a, true);
        long file = CommandSqlSupport.positiveId(p.get(1));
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
        CommandSqlSupport.requireCount(p, 1);
        long fileId = downloadablePrimaryFileId(c, p.get(0));
        // No path, URL, or bytes are returned to the requester.
        return "Solicitud registrada en el outbox (referencia de archivo " + fileId + ").";
    }

    private String upload(List<String> p, Connection c, EnvelopeAuthenticator.Actor actor, JsonNode source,
                          boolean signedLocal, PrivateAttachmentStore store, List<String> storedKeys)
            throws SQLException, CommandParser.CommandException {
        CommandSqlSupport.requireCount(p, 2);
        if (!signedLocal || store == null || source == null || !Set.of("true", "false").contains(p.get(1))
                || actor == null || !CommandSqlSupport.ACADEMIC.contains(actor.role())) {
            throw new CommandParser.CommandException("attachments");
        }
        JsonNode nameNode = source.path("filename"), mimeNode = source.path("mime_type"), contentNode = source.path("content_base64");
        if (!nameNode.isTextual() || !mimeNode.isTextual() || !contentNode.isTextual()) {
            throw new CommandParser.CommandException("attachments");
        }
        String filename = nameNode.textValue();
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        byte[] bytes;
        try { bytes = java.util.Base64.getDecoder().decode(contentNode.textValue()); }
        catch (IllegalArgumentException e) { throw new CommandParser.CommandException("attachments"); }
        if (!filename.matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,250}\\.(pdf|doc|docx)")
                || filename.contains("..") || filename.length() > 255
                || !PrivateAttachmentStore.matchesContent(extension, mimeNode.textValue(), bytes)) {
            throw new CommandParser.CommandException("attachments");
        }
        long productId = CommandSqlSupport.ownedProduct(p.get(0), c, actor, true);
        try (PreparedStatement lock = c.prepareStatement("SELECT id FROM academic_products WHERE id=? FOR UPDATE")) {
            lock.setLong(1, productId);
            try (ResultSet ignored = lock.executeQuery()) { if (!ignored.next()) throw new CommandParser.CommandException("not_found"); }
        }
        boolean makePrimary = p.get(1).equals("true") || !CommandSqlSupport.hasPrimary(c, productId);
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

    public long downloadablePrimaryFileId(Connection c, String code)
            throws SQLException, CommandParser.CommandException {
        long product = CommandSqlSupport.productId(code, c);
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

    public static void attachDownloadReference(Connection c, UUID outboxId, long fileId) throws SQLException {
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
    public static UploadAttachment validateUploadAttachment(boolean signedLocal, boolean localEnvironment,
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

    public record UploadAttachment(String filename, String mimeType, byte[] bytes) {}
}
