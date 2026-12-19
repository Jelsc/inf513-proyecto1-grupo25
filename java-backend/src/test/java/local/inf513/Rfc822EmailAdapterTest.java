package local.inf513;

import local.inf513.email.inbound.EmailEnvelopeDecoder;
import local.inf513.email.inbound.Rfc822EmailAdapter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Rfc822EmailAdapterTest {
    private final Rfc822EmailAdapter adapter = new Rfc822EmailAdapter();
    private final EmailEnvelopeDecoder decoder =
            new EmailEnvelopeDecoder("repository@p1.invalid", "example.invalid");

    @Test
    void parsesPlainTextAndMultipartPlainBody() throws Exception {
        String plain = """
                From: Reader Name <reader@example.invalid>
                To: repository@p1.invalid
                Message-ID: <plain=abc@example.invalid>
                Subject: AYUDA[]
                Content-Type: text/plain; charset=UTF-8

                hello plain body
                """;
        var envelope = decoder.decode(adapter.toEnvelope(plain.getBytes(StandardCharsets.UTF_8)));
        assertEquals("reader@example.invalid", envelope.from());
        assertEquals("AYUDA[]", envelope.subject());
        assertTrue(envelope.body().contains("hello plain body"));

        String multipart = "From: reader@example.invalid\r\n"
                + "To: repository@p1.invalid\r\nMessage-ID: <multi@example.invalid>\r\n"
                + "Subject: AYUDA[]\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/alternative; boundary=\"b\"\r\n\r\n"
                + "--b\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nplain alternative\r\n"
                + "--b\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n<b>html</b>\r\n--b--\r\n";
        assertTrue(decoder.decode(adapter.toEnvelope(multipart.getBytes(StandardCharsets.UTF_8)))
                .body().contains("plain alternative"));
    }

    @Test
    void validatesAttachmentsAndRejectsMalformedMimeAndHeaderInjection() throws Exception {
        String validAttachment = "From: reader@example.invalid\r\nTo: repository@p1.invalid\r\n"
                + "Message-ID: <file@example.invalid>\r\nSubject: AYUDA[]\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n"
                + "--b\r\nContent-Type: text/plain\r\n\r\nbody\r\n"
                + "--b\r\nContent-Type: application/pdf; name=\"study.pdf\"\r\n"
                + "Content-Disposition: attachment; filename=\"study.pdf\"\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\nJVBERg==\r\n--b--\r\n";
        var decoded = decoder.decode(adapter.toEnvelope(validAttachment.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, decoded.attachments().size());
        assertEquals("study.pdf", decoded.attachments().get(0).path("filename").textValue());

        assertThrows(EmailEnvelopeDecoder.EnvelopeException.class,
                () -> adapter.toEnvelope("not an email".getBytes(StandardCharsets.UTF_8)));
        assertThrows(EmailEnvelopeDecoder.EnvelopeException.class,
                () -> decoder.decode("{\"from\":\"reader@example.invalid\","
                        + "\"to\":\"repository@p1.invalid\",\"message_id\":\"<injection@example.invalid>\","
                        + "\"subject\":\"good\\r\\nBcc: victim@invalid\"}"));
    }

    @Test
    void rejectsOversizeAttachmentAndUnsafeFilename() throws Exception {
        String oversized = Base64.getEncoder().encodeToString(new byte[5 * 1024 * 1024 + 1]);
        String raw = "From: reader@example.invalid\r\nTo: repository@p1.invalid\r\n"
                + "Message-ID: <large@example.invalid>\r\nSubject: AYUDA[]\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n"
                + "--b\r\nContent-Type: application/pdf; name=\"study.pdf\"\r\n"
                + "Content-Disposition: attachment; filename=\"study.pdf\"\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\n" + oversized + "\r\n--b--\r\n";
        assertThrows(EmailEnvelopeDecoder.EnvelopeException.class,
                () -> adapter.toEnvelope(raw.getBytes(StandardCharsets.US_ASCII)));

        String traversal = raw.replace("study.pdf", "../study.pdf");
        assertThrows(EmailEnvelopeDecoder.EnvelopeException.class,
                () -> adapter.toEnvelope(traversal.getBytes(StandardCharsets.US_ASCII)));
    }
}
