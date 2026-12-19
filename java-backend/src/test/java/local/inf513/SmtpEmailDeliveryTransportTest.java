package local.inf513;

import local.inf513.email.outbound.SmtpEmailDeliveryTransport;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmtpEmailDeliveryTransportTest {
    @Test
    void repliesContainPlainTextFirstAndEscapedHtmlAlternative() throws Exception {
        String body = "Success\n<Reference & \"details\">";
        MimeMultipart multipart = SmtpEmailDeliveryTransport.buildReplyContent(body, null, null, null);

        assertTrue(multipart.getContentType().startsWith("multipart/alternative"));
        assertEquals(2, multipart.getCount());
        assertEquals("text/plain", multipart.getBodyPart(0).getContentType().split(";")[0]);
        assertEquals(body, multipart.getBodyPart(0).getContent());
        assertEquals("text/html", multipart.getBodyPart(1).getContentType().split(";")[0]);
        String html = (String) multipart.getBodyPart(1).getContent();
        assertTrue(html.contains("&lt;Reference &amp; &quot;details&quot;&gt;"));
        assertTrue(html.contains("white-space:pre-wrap"));
        assertTrue(!html.contains("<Reference"));
    }

    @Test
    void attachmentsRemainInMixedMultipartAlongsideBothReplyAlternatives() throws Exception {
        MimeMultipart multipart = SmtpEmailDeliveryTransport.buildReplyContent(
                "Reply", "paper.pdf", "application/pdf", new byte[]{1, 2, 3});

        assertTrue(multipart.getContentType().startsWith("multipart/mixed"));
        assertEquals(2, multipart.getCount());
        MimeBodyPart body = (MimeBodyPart) multipart.getBodyPart(0);
        MimeMultipart alternatives = (MimeMultipart) body.getContent();
        assertTrue(alternatives.getContentType().startsWith("multipart/alternative"));
        assertEquals(2, alternatives.getCount());
        assertEquals("paper.pdf", multipart.getBodyPart(1).getFileName());
    }
}
