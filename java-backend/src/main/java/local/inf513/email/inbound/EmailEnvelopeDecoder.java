package local.inf513.email.inbound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class EmailEnvelopeDecoder {
    private static final int MAX_MESSAGE_BYTES = 7_500_000;
    private static final int MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024;
    private static final int MAX_SUBJECT_BYTES = 2_048;
    private static final Pattern EMAIL = Pattern.compile(
            "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9.-]+$");
    private static final Pattern MESSAGE_ID = Pattern.compile(
            "^<[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,100}@[A-Za-z0-9.-]{1,100}>$");
    private static final Pattern ENCODED_WORD = Pattern.compile(
            "=\\?([^?\\s]+)\\?([bBqQ])\\?([^?]*)\\?=");
    private static final Set<String> ALLOWED = Set.of(
            "from", "to", "message_id", "subject", "body", "attachments",
            "auto_submitted", "precedence", "reply_to", "return_path", "auth");

    private final ObjectMapper json = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final String recipient;
    private final Set<String> originDomains;

    public EmailEnvelopeDecoder(String recipient, String domains) {
        this.recipient = recipient.toLowerCase(Locale.ROOT);
        this.originDomains = new HashSet<>();
        for (String domain : domains.split(",", -1)) {
            originDomains.add(domain.toLowerCase(Locale.ROOT));
        }
    }

    public EmailEnvelope decode(String raw) throws EnvelopeException {
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new EnvelopeException("message_size");
        }
        JsonNode root;
        try {
            root = json.readTree(raw);
        } catch (JsonProcessingException exception) {
            throw new EnvelopeException("envelope");
        }
        if (root == null || !root.isObject()) {
            throw new EnvelopeException("envelope");
        }
        var fields = root.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!ALLOWED.contains(field)) {
                throw new EnvelopeException("envelope");
            }
        }
        for (String required : new String[]{"from", "to", "message_id", "subject"}) {
            if (!root.has(required) || !root.get(required).isTextual()) {
                throw new EnvelopeException("envelope");
            }
        }
        JsonNode attachments = root.path("attachments");
        if (!attachments.isMissingNode() && !attachments.isArray()) {
            throw new EnvelopeException("attachments");
        }
        if (attachments.size() > 1) {
            throw new EnvelopeException("attachments");
        }
        if (!attachments.isMissingNode() && !attachments.isEmpty()) {
            validateAttachment(attachments.get(0));
        }

        String from = root.get("from").textValue();
        String to = root.get("to").textValue();
        String messageId = root.get("message_id").textValue();
        String rawSubject = root.get("subject").textValue();
        String body = optionalText(root, "body", "");
        String autoSubmitted = optionalText(root, "auto_submitted", "no");
        String precedence = optionalText(root, "precedence", "");
        String replyTo = optionalText(root, "reply_to", from);
        String returnPath = optionalText(root, "return_path", from);

        for (String header : new String[]{from, to, messageId, rawSubject,
                autoSubmitted, precedence, replyTo, returnPath}) {
            if (hasControl(header)) {
                throw new EnvelopeException("headers");
            }
        }
        if (from.length() > 254 || to.length() > 254 || !EMAIL.matcher(from).matches()
                || !EMAIL.matcher(to).matches()) {
            throw new EnvelopeException("address");
        }
        from = from.toLowerCase(Locale.ROOT);
        to = to.toLowerCase(Locale.ROOT);
        if (!MESSAGE_ID.matcher(messageId).matches()
                || rawSubject.getBytes(StandardCharsets.UTF_8).length > MAX_SUBJECT_BYTES) {
            throw new EnvelopeException("headers");
        }
        if (!to.equals(recipient) || from.equals(to)
                || !originDomains.contains(from.substring(from.lastIndexOf('@') + 1))
                || !replyTo.equals(from) || !returnPath.equals(from)) {
            throw new EnvelopeException("origin");
        }
        if (!autoSubmitted.equalsIgnoreCase("no")
                || !(precedence.isEmpty() || precedence.equalsIgnoreCase("normal"))
                || Pattern.compile("(?:no[._-]?reply|mailer-daemon|postmaster)", Pattern.CASE_INSENSITIVE)
                .matcher(from.substring(0, from.indexOf('@'))).find()) {
            throw new EnvelopeException("loop");
        }

        return new EmailEnvelope(from, to, messageId, rawSubject, decodeSubject(rawSubject), body,
                autoSubmitted, precedence, replyTo, returnPath,
                attachments.isMissingNode() ? json.createArrayNode() : attachments.deepCopy(),
                root.has("auth"), root.get("auth"));
    }

    private void validateAttachment(JsonNode attachment) throws EnvelopeException {
        if (!attachment.isObject() || attachment.size() != 3
                || !attachment.path("filename").isTextual() || !attachment.path("mime_type").isTextual()
                || !attachment.path("content_base64").isTextual()) {
            throw new EnvelopeException("attachments");
        }
        String filename = attachment.path("filename").textValue();
        String mime = attachment.path("mime_type").textValue();
        int dot = filename.lastIndexOf('.');
        String extension = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        String expected = switch (extension) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> "";
        };
        String encoded = attachment.path("content_base64").textValue();
        if (filename.isBlank() || filename.length() > 255 || filename.startsWith(".")
                || filename.contains("..") || filename.contains("/") || filename.contains("\\")
                || hasControl(filename) || !mime.equals(expected)
                || encoded.length() > 6_990_508) {
            throw new EnvelopeException("attachments");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            if (decoded.length == 0 || decoded.length > MAX_ATTACHMENT_BYTES
                    || !Base64.getEncoder().encodeToString(decoded).equals(encoded)) {
                throw new EnvelopeException("attachments");
            }
        } catch (IllegalArgumentException exception) {
            throw new EnvelopeException("attachments");
        }
    }

    private String optionalText(JsonNode root, String key, String fallback) throws EnvelopeException {
        if (!root.has(key)) {
            return fallback;
        }
        if (!root.get(key).isTextual()) {
            throw new EnvelopeException("headers");
        }
        return root.get(key).textValue();
    }

    private boolean hasControl(String text) {
        return text.codePoints().anyMatch(codePoint -> codePoint < 0x20 || codePoint == 0x7f);
    }

    private String decodeSubject(String subject) throws EnvelopeException {
        Matcher matcher = ENCODED_WORD.matcher(subject);
        StringBuilder decoded = new StringBuilder();
        int cursor = 0;
        boolean previousEncodedWord = false;
        while (matcher.find()) {
            String between = subject.substring(cursor, matcher.start());
            if (!(previousEncodedWord && between.isBlank())) {
                decoded.append(between);
            }
            try {
                byte[] bytes = matcher.group(2).equalsIgnoreCase("B")
                        ? Base64.getDecoder().decode(matcher.group(3))
                        : decodeQ(matcher.group(3));
                decoded.append(Charset.forName(matcher.group(1)).newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)));
            } catch (IllegalArgumentException | CharacterCodingException exception) {
                throw new EnvelopeException("mime_subject");
            }
            cursor = matcher.end();
            previousEncodedWord = true;
        }
        String tail = subject.substring(cursor);
        if (!(previousEncodedWord && tail.isBlank())) {
            decoded.append(tail);
        }
        if (decoded.toString().contains("=?")) {
            throw new EnvelopeException("mime_subject");
        }
        String result = decoded.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_SUBJECT_BYTES || hasControl(result)) {
            throw new EnvelopeException("mime_subject");
        }
        return result;
    }

    private byte[] decodeQ(String value) {
        byte[] output = new byte[value.length()];
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '_') {
                output[count++] = (byte) ' ';
            } else if (current == '=') {
                if (i + 2 >= value.length()) {
                    throw new IllegalArgumentException();
                }
                int high = Character.digit(value.charAt(++i), 16);
                int low = Character.digit(value.charAt(++i), 16);
                if (high < 0 || low < 0) {
                    throw new IllegalArgumentException();
                }
                output[count++] = (byte) ((high << 4) + low);
            } else if (current <= 0x7f) {
                output[count++] = (byte) current;
            } else {
                throw new IllegalArgumentException();
            }
        }
        return java.util.Arrays.copyOf(output, count);
    }

    public record EmailEnvelope(String from, String to, String messageId, String rawSubject,
                                String subject, String body, String autoSubmitted, String precedence,
                                String replyTo, String returnPath, JsonNode attachments,
                                boolean authPresent, JsonNode auth) {}

    public static final class EnvelopeException extends Exception {
        private final String reason;

        public EnvelopeException(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }
}
