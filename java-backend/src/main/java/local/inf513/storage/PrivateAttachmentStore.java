package local.inf513.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.zip.ZipInputStream;

/** Writes only generated, private keys compatible with the existing academic_private disk. */
public final class PrivateAttachmentStore {
    private final Path root;

    public PrivateAttachmentStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public String store(String extension, byte[] bytes) throws IOException {
        String key = "email-imports/" + UUID.randomUUID() + "/" + UUID.randomUUID() + "." + extension;
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root)) throw new IOException("invalid storage key");
        Files.createDirectories(target.getParent());
        Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return key;
    }

    public void delete(String key) {
        try {
            Path target = root.resolve(key).normalize();
            if (target.startsWith(root)) Files.deleteIfExists(target);
        } catch (IOException ignored) {
            // The existing local-only reconciliation command removes old unreferenced keys.
        }
    }

    public static boolean matchesContent(String extension, String mime, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 5 * 1024 * 1024) return false;
        return switch (extension) {
            case "pdf" -> mime.equals("application/pdf") && starts(bytes, "%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            case "doc" -> mime.equals("application/msword") && prefix(bytes,
                    new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});
            case "docx" -> mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    && validDocx(bytes);
            default -> false;
        };
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static boolean starts(byte[] bytes, byte[] prefix) { return prefix(bytes, prefix); }

    private static boolean validDocx(byte[] bytes) {
        if (!prefix(bytes, new byte[]{'P', 'K', 3, 4})) return false;
        boolean contentTypes = false, document = false;
        int entries = 0, total = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 200) return false;
                contentTypes |= entry.getName().equals("[Content_Types].xml");
                document |= entry.getName().equals("word/document.xml");
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    total += count;
                    if (total > 20 * 1024 * 1024) return false;
                }
                zip.closeEntry();
            }
            return contentTypes && document;
        } catch (IOException exception) {
            return false;
        }
    }

    private static boolean prefix(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (bytes[i] != prefix[i]) return false;
        return true;
    }
}
