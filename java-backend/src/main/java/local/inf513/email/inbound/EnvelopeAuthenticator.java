package local.inf513.email.inbound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class EnvelopeAuthenticator {
    private static final Pattern NONCE = Pattern.compile("[a-f0-9]{32,64}");
    private static final Pattern SIGNATURE = Pattern.compile("[a-f0-9]{64}");
    private static final Set<String> ROLES = Set.of("administrator", "teacher", "student");
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> trustKeys;

    public EnvelopeAuthenticator(Map<String, String> trustKeys, boolean localEnvironment) {
        this(trustKeys);
    }

    public EnvelopeAuthenticator(Map<String, String> trustKeys) {
        this.trustKeys = Map.copyOf(trustKeys);
    }

    public Actor authenticate(EmailEnvelopeDecoder.EmailEnvelope envelope, boolean signedMode,
                              Connection connection) throws AuthenticationException, SQLException {
        if (!signedMode) {
            if (envelope.authPresent()) {
                throw new AuthenticationException("authentication");
            }
            return null;
        }
        if (!envelope.authPresent() || envelope.auth() == null
                || !envelope.auth().isObject() || envelope.auth().size() != 3) {
            throw new AuthenticationException("authentication");
        }

        JsonNode auth = envelope.auth();
        JsonNode timestampNode = auth.get("timestamp");
        JsonNode nonceNode = auth.get("nonce");
        JsonNode signatureNode = auth.get("signature");
        if (timestampNode == null || !timestampNode.isIntegralNumber() || !timestampNode.canConvertToLong()
                || nonceNode == null || !nonceNode.isTextual() || !NONCE.matcher(nonceNode.textValue()).matches()
                || signatureNode == null || !signatureNode.isTextual()
                || !SIGNATURE.matcher(signatureNode.textValue()).matches()) {
            throw new AuthenticationException("authentication");
        }

        long timestamp = timestampNode.longValue();
        long now = Instant.now().getEpochSecond();
        if (timestamp < now - 300 || timestamp > now + 300) {
            throw new AuthenticationException("authentication");
        }
        String nonce = nonceNode.textValue();
        String secret = trustKeys.get(envelope.from());
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new AuthenticationException("authentication");
        }

        byte[] expected = hmac(canonical(envelope, timestamp, nonce), secret);
        byte[] supplied;
        try {
            supplied = HexFormat.of().parseHex(signatureNode.textValue());
        } catch (IllegalArgumentException exception) {
            throw new AuthenticationException("authentication");
        }
        if (!MessageDigest.isEqual(expected, supplied)) {
            throw new AuthenticationException("authentication");
        }

        try (PreparedStatement select = connection.prepareStatement("""
                SELECT u.id, r.name AS role, u.is_active
                FROM users u JOIN roles r ON r.id = u.role_id
                WHERE u.email = ? FOR UPDATE OF u
                """)) {
            select.setString(1, envelope.from());
            try (ResultSet user = select.executeQuery()) {
                if (!user.next() || !user.getBoolean("is_active")
                        || !ROLES.contains(user.getString("role"))) {
                    throw new AuthenticationException("authentication");
                }
                return new Actor(user.getLong("id"), user.getString("role"),
                        sha256(envelope.from() + ":" + nonce));
            }
        }
    }

    public String canonical(EmailEnvelopeDecoder.EmailEnvelope envelope, long timestamp, String nonce) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("from", envelope.from());
        values.put("to", envelope.to());
        values.put("message_id", envelope.messageId());
        values.put("subject", envelope.rawSubject());
        values.put("body", envelope.body());
        java.util.List<Map<String, Object>> attachments = new java.util.ArrayList<>();
        for (JsonNode attachment : envelope.attachments()) {
            try {
                byte[] content = java.util.Base64.getDecoder().decode(
                        attachment.path("content_base64").textValue());
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("filename", attachment.path("filename").textValue());
                metadata.put("mime_type", attachment.path("mime_type").textValue());
                metadata.put("decoded_size", content.length);
                metadata.put("content_digest", HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(content)));
                attachments.add(metadata);
            } catch (NoSuchAlgorithmException | IllegalArgumentException exception) {
                throw new IllegalStateException("Unable to canonicalize email attachment");
            }
        }
        values.put("attachments", attachments);
        values.put("auto_submitted", envelope.autoSubmitted());
        values.put("precedence", envelope.precedence());
        values.put("reply_to", envelope.replyTo());
        values.put("return_path", envelope.returnPath());
        values.put("timestamp", timestamp);
        values.put("nonce", nonce);
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to canonicalize signed envelope");
        }
    }

    private byte[] hmac(String payload, String secret) throws AuthenticationException {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException exception) {
            throw new AuthenticationException("authentication");
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record Actor(long id, String role, String nonceHash) {}

    public static final class AuthenticationException extends Exception {
        private final String reason;

        public AuthenticationException(String reason) {
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }
}
