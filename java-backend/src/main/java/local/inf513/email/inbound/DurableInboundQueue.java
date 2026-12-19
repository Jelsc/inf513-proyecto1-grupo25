package local.inf513.email.inbound;

import com.fasterxml.jackson.databind.ObjectMapper;
import local.inf513.email.pipeline.EmailPipeline;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;

/**
 * Bounded encrypted disk spool. Its key is provided out-of-band and must not
 * be stored in the spool volume. A request is acknowledged only after its
 * encrypted record has been atomically moved into the pending directory.
 */
public final class DurableInboundQueue {
    private static final int MAX_ENTRIES = 1_000;
    private static final long MAX_BYTES = 64L * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Path directory;
    private final byte[] key;

    public DurableInboundQueue(Path directory, String base64Key) {
        this.directory = directory;
        try {
            this.key = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("P1_INBOUND_QUEUE_KEY must be base64", exception);
        }
        if (key.length != 32) {
            throw new IllegalStateException("P1_INBOUND_QUEUE_KEY must decode to 32 bytes");
        }
        try {
            Files.createDirectories(directory);
            try (var files = Files.list(directory)) {
                for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".tmp")).toList()) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to initialize inbound queue", exception);
        }
    }

    public synchronized String enqueue(String payload, boolean signedMode) throws IOException {
        byte[] plain = JSON.writeValueAsBytes(new Record(payload, signedMode, 0, 0));
        String id = hex(sha256((signedMode + "\n" + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path target = directory.resolve(id + ".pending");
        if (Files.exists(target)) return id;
        try (var files = Files.list(directory)) {
            List<Path> pending = files.filter(path -> path.getFileName().toString().endsWith(".pending")).toList();
            long bytes = 0;
            for (Path file : pending) bytes += Files.size(file);
            if (pending.size() >= MAX_ENTRIES || bytes + plain.length + 64 > MAX_BYTES) {
                throw new QueueFullException();
            }
        }
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, nonce, plain);
        Path temp = Files.createTempFile(directory, id, ".tmp");
        try {
            writeAndSync(temp, nonce, encrypted);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.FileAlreadyExistsException duplicate) {
                return id;
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return id;
    }

    public synchronized int replay(EmailPipeline pipeline) throws IOException {
        int processed = 0;
        List<Path> entries;
        try (var files = Files.list(directory)) {
            entries = files.filter(path -> path.getFileName().toString().endsWith(".pending"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
        }
        for (Path entry : entries) {
            try {
                byte[] data = Files.readAllBytes(entry);
                if (data.length < 13) throw new IOException("Invalid encrypted queue record");
                byte[] nonce = java.util.Arrays.copyOfRange(data, 0, 12);
                byte[] ciphertext = java.util.Arrays.copyOfRange(data, 12, data.length);
                Record record = JSON.readValue(crypt(Cipher.DECRYPT_MODE, nonce, ciphertext), Record.class);
                if (record.nextAttemptAt() > System.currentTimeMillis()) continue;
                EmailPipeline.IngestResult result = pipeline.ingest(record.payload(), record.signedMode());
                if ("unavailable".equals(result.resultCode())) {
                    int attempts = record.attempts() + 1;
                    long delaySeconds = Math.min(3600, 5L << Math.min(attempts - 1, 10));
                    writeRecord(entry, new Record(record.payload(), record.signedMode(),
                            System.currentTimeMillis() + delaySeconds * 1000, attempts));
                    continue;
                }
                Files.deleteIfExists(entry);
                processed++;
            } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
                // Do not execute corrupt/tampered records; retain for operator recovery.
                throw new IOException("Unable to authenticate inbound queue record", failure);
            }
        }
        return processed;
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] input) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            return cipher.doFinal(input);
        } catch (javax.crypto.AEADBadTagException exception) {
            throw new IOException("Inbound queue record authentication failed", exception);
        } catch (java.security.GeneralSecurityException exception) {
            throw new IOException("Unable to encrypt/decrypt inbound queue record", exception);
        }
    }

    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    private static String hex(byte[] value) { return java.util.HexFormat.of().formatHex(value); }

    private void writeRecord(Path target, Record record) throws IOException {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, nonce, JSON.writeValueAsBytes(record));
        Path temp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
        try {
            writeAndSync(temp, nonce, encrypted);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeAndSync(Path file, byte[] nonce, byte[] encrypted) throws IOException {
        try (var channel = java.nio.channels.FileChannel.open(file,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            var bytes = java.nio.ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted);
            bytes.flip();
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    public record Record(String payload, boolean signedMode, long nextAttemptAt, int attempts) {}

    public static final class QueueFullException extends IOException {}
}
