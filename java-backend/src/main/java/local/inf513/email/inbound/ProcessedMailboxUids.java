package local.inf513.email.inbound;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/** Encrypted, durable local acknowledgement store for POP3 UIDLs. */
public final class ProcessedMailboxUids {
    private static final int MAX_UIDS = 100_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Path directory;
    private final byte[] key;

    public ProcessedMailboxUids(Path directory, String base64Key) {
        this.directory = directory;
        try {
            this.key = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("P1_INBOUND_QUEUE_KEY must be base64", exception);
        }
        if (key.length != 32) throw new IllegalStateException("P1_INBOUND_QUEUE_KEY must decode to 32 bytes");
        try {
            Files.createDirectories(directory);
            try (var files = Files.list(directory)) {
                for (Path tempFile : files.filter(path -> path.getFileName().toString().endsWith(".tmp")).toList()) {
                    Files.deleteIfExists(tempFile);
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to initialize POP3 checkpoint store", exception);
        }
    }

    public synchronized boolean contains(String uid) throws IOException {
        Path marker = marker(uid);
        if (!Files.exists(marker)) return false;
        String stored = new String(decrypt(Files.readAllBytes(marker)), java.nio.charset.StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(stored.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                uid.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new IOException("POP3 checkpoint integrity failure");
        }
        return true;
    }

    public synchronized void mark(String uid) throws IOException {
        if (contains(uid)) return;
        try (var files = Files.list(directory)) {
            if (files.filter(path -> path.getFileName().toString().endsWith(".uid")).count() >= MAX_UIDS) {
                throw new IOException("POP3 checkpoint capacity reached");
            }
        }
        byte[] plain = uid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] cipherText = encrypt(plain, nonce);
        Path temp = Files.createTempFile(directory, "uid-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer data = ByteBuffer.allocate(nonce.length + cipherText.length)
                        .put(nonce).put(cipherText);
                data.flip();
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(temp, marker(uid), StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileAlreadyExistsException ignored) {
            // A concurrent/retried delivery already persisted the same UID.
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Path marker(String uid) throws IOException {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(uid.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return directory.resolve(digest + ".uid");
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable", exception);
        }
    }

    private byte[] encrypt(byte[] plaintext, byte[] nonce) throws IOException {
        return cipher(Cipher.ENCRYPT_MODE, nonce, plaintext);
    }

    private byte[] decrypt(byte[] data) throws IOException {
        if (data.length < 13) throw new IOException("Invalid POP3 checkpoint");
        return cipher(Cipher.DECRYPT_MODE, Arrays.copyOfRange(data, 0, 12),
                Arrays.copyOfRange(data, 12, data.length));
    }

    private byte[] cipher(int mode, byte[] nonce, byte[] value) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            return cipher.doFinal(value);
        } catch (java.security.GeneralSecurityException exception) {
            throw new IOException("POP3 checkpoint authentication failed", exception);
        }
    }
}
