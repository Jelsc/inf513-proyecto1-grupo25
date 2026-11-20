package local.inf513;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.Multipart;
import jakarta.mail.BodyPart;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Properties;

/**
 * Converts a bounded RFC822 message to the existing normalized JSON-envelope
 * boundary. Parsing is deliberately separate from command execution.
 */
final class Rfc822EmailAdapter {
    static final int MAX_RAW_BYTES = 7_500_000;
    private static final int MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    String toEnvelope(byte[] raw) throws EmailEnvelopeDecoder.EnvelopeException {
        if (raw == null || raw.length == 0 || raw.length > MAX_RAW_BYTES) {
            throw new EmailEnvelopeDecoder.EnvelopeException("message_size");
        }
        try {
            MimeMessage message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(raw));
            ObjectNode envelope = JSON.createObjectNode();
            envelope.put("from", singleAddress(message.getFrom()));
            envelope.put("to", singleAddress(message.getRecipients(jakarta.mail.Message.RecipientType.TO)));
            String[] ids = message.getHeader("Message-ID");
            if (ids == null || ids.length != 1) {
                throw new EmailEnvelopeDecoder.EnvelopeException("headers");
            }
            envelope.put("message_id", ids[0].trim());
            String[] subjects = message.getHeader("Subject");
            if (subjects == null || subjects.length != 1) {
                throw new EmailEnvelopeDecoder.EnvelopeException("headers");
            }
            envelope.put("subject", subjects[0]);

            String[] auto = message.getHeader("Auto-Submitted");
            envelope.put("auto_submitted", auto == null ? "no" : oneHeader(auto));
            String[] precedence = message.getHeader("Precedence");
            envelope.put("precedence", precedence == null ? "" : oneHeader(precedence));
            String[] replyTo = message.getHeader("Reply-To");
            envelope.put("reply_to", replyTo == null ? envelope.get("from").textValue()
                    : singleAddress(InternetAddress.parse(MimeUtility.decodeText(oneHeader(replyTo)), true)));
            String[] returnPath = message.getHeader("Return-Path");
            envelope.put("return_path", returnPath == null ? envelope.get("from").textValue()
                    : singleAddress(InternetAddress.parse(MimeUtility.decodeText(oneHeader(returnPath)), true)));

            String[] timestamps = message.getHeader("X-P1-Timestamp");
            String[] nonces = message.getHeader("X-P1-Nonce");
            String[] signatures = message.getHeader("X-P1-Signature");
            int authHeaders = (timestamps == null ? 0 : 1) + (nonces == null ? 0 : 1)
                    + (signatures == null ? 0 : 1);
            if (authHeaders != 0 && authHeaders != 3) {
                throw new EmailEnvelopeDecoder.EnvelopeException("authentication");
            }
            if (authHeaders == 3) {
                ObjectNode auth = envelope.putObject("auth");
                String timestamp = oneHeader(timestamps);
                if (!timestamp.matches("[0-9]{1,12}")) {
                    throw new EmailEnvelopeDecoder.EnvelopeException("authentication");
                }
                auth.put("timestamp", Long.parseLong(timestamp));
                auth.put("nonce", oneHeader(nonces));
                auth.put("signature", oneHeader(signatures));
            }

            ArrayNode attachments = envelope.putArray("attachments");
            String body = collect(message, attachments, new Counter());
            envelope.put("body", body);
            return JSON.writeValueAsString(envelope);
        } catch (EmailEnvelopeDecoder.EnvelopeException exception) {
            throw exception;
        } catch (MessagingException | IOException | RuntimeException exception) {
            throw new EmailEnvelopeDecoder.EnvelopeException("mime");
        }
    }

    private String collect(jakarta.mail.Part part, ArrayNode attachments, Counter counter)
            throws MessagingException, IOException, EmailEnvelopeDecoder.EnvelopeException {
        Object content = part.getContent();
        if (content instanceof Multipart multipart) {
            String plain = "";
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                if (isAttachment(child)) {
                    addAttachment(child, attachments, counter);
                } else {
                    String value = collect(child, attachments, counter);
                    if (!value.isEmpty() && plain.isEmpty()) {
                        plain = value;
                    }
                }
            }
            return plain;
        }
        if (isAttachment(part)) {
            addAttachment(part, attachments, counter);
            return "";
        }
        if (content instanceof String text && part.isMimeType("text/plain")) {
            return text;
        }
        return "";
    }

    private boolean isAttachment(jakarta.mail.Part part) throws MessagingException {
        return jakarta.mail.Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())
                || part.getFileName() != null;
    }

    private void addAttachment(jakarta.mail.Part part, ArrayNode attachments, Counter counter)
            throws MessagingException, IOException, EmailEnvelopeDecoder.EnvelopeException {
        if (++counter.value > 1) {
            throw new EmailEnvelopeDecoder.EnvelopeException("attachments");
        }
        String filename = MimeUtility.decodeText(part.getFileName() == null ? "" : part.getFileName());
        String mime = part.getContentType().split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        String expectedMime = switch (extension(filename)) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> "";
        };
        if (filename.isBlank() || filename.length() > 255 || filename.startsWith(".")
                || filename.contains("..") || filename.contains("/") || filename.contains("\\")
                || filename.codePoints().anyMatch(c -> c < 0x20 || c == 0x7f)
                || !mime.equals(expectedMime)) {
            throw new EmailEnvelopeDecoder.EnvelopeException("attachments");
        }
        try (var input = part.getInputStream(); var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > MAX_ATTACHMENT_BYTES) {
                    throw new EmailEnvelopeDecoder.EnvelopeException("attachments");
                }
                output.write(buffer, 0, read);
            }
            byte[] bytes = output.toByteArray();
            if (bytes.length == 0) {
                throw new EmailEnvelopeDecoder.EnvelopeException("attachments");
            }
            attachments.addObject().put("filename", filename).put("mime_type", mime)
                    .put("content_base64", Base64.getEncoder().encodeToString(bytes));
        }
    }

    private String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private String singleAddress(Address[] addresses) throws EmailEnvelopeDecoder.EnvelopeException {
        if (addresses == null || addresses.length != 1 || !(addresses[0] instanceof InternetAddress address)
                || address.isGroup() || address.getAddress() == null
                || address.getPersonal() != null) {
            throw new EmailEnvelopeDecoder.EnvelopeException("address");
        }
        return address.getAddress();
    }

    private String oneHeader(String[] values) throws EmailEnvelopeDecoder.EnvelopeException {
        if (values.length != 1 || values[0].codePoints().anyMatch(c -> c == '\r' || c == '\n'
                || c == 0x7f || (c < 0x20 && c != '\t'))) {
            throw new EmailEnvelopeDecoder.EnvelopeException("headers");
        }
        return values[0].trim();
    }

    private static final class Counter {
        private int value;
    }
}
