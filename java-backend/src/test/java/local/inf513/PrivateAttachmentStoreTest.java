package local.inf513;

import local.inf513.storage.PrivateAttachmentStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PrivateAttachmentStoreTest {
    @TempDir Path temporary;

    @Test
    void writesOnlyGeneratedRelativeKeysAndCanCompensate() throws Exception {
        PrivateAttachmentStore store = new PrivateAttachmentStore(temporary);
        byte[] pdf = "%PDF-1.7 fixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String key = store.store("pdf", pdf);

        assertTrue(key.matches("email-imports/[0-9a-f-]{36}/[0-9a-f-]{36}\\.pdf"));
        assertArrayEquals(pdf, Files.readAllBytes(temporary.resolve(key)));
        store.delete(key);
        assertFalse(Files.exists(temporary.resolve(key)));
    }

    @Test
    void checksContentSignatureAndDeclaredMimeInsteadOfFilenameOnly() {
        byte[] pdf = "%PDF-1.7 fixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertTrue(PrivateAttachmentStore.matchesContent("pdf", "application/pdf", pdf));
        assertFalse(PrivateAttachmentStore.matchesContent("pdf", "text/plain", pdf));
        assertFalse(PrivateAttachmentStore.matchesContent("doc", "application/msword", pdf));
        assertFalse(PrivateAttachmentStore.matchesContent("pdf", "application/pdf", new byte[0]));
    }
}
