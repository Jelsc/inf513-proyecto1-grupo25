package local.inf513.email.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Deterministic JSON canonicalization, hashing, truncation, and failure diagnostics for the email pipeline. */
final class EmailJsonCanonicalizer {
    private EmailJsonCanonicalizer() {}

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static String truncateUtf8(String value, int maxBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    static String diagnostic(SQLException exception) {
        String value = exception.getClass().getName() + ":" + exception.getErrorCode();
        return value.length() <= 255 ? value : value.substring(0, 255);
    }

    static String diagnostic(Exception exception) {
        if (exception instanceof SQLException sqlException) {
            return diagnostic(sqlException);
        }
        // Preserve structured failure information, never provider text or credentials.
        StringBuilder details = new StringBuilder(exception.getClass().getSimpleName());
        Throwable current = exception;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int depth = 0; current != null && depth < 6 && visited.add(current); depth++) {
            if (current instanceof SMTPSendFailedException smtp) {
                details.append(":smtp=").append(smtp.getReturnCode());
            }
            Throwable next = current.getCause();
            if (next == null && current instanceof MessagingException mail) {
                next = mail.getNextException();
            }
            if (next != null) details.append(">").append(next.getClass().getSimpleName());
            current = next;
        }
        String value = details.toString();
        return value.length() <= 255 ? value : value.substring(0, 255);
    }

    static String phpJson(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        if (value instanceof Map<?, ?> values) {
            return "{" + values.entrySet().stream()
                    .map(entry -> phpJson(entry.getKey().toString()) + ":" + phpJson(entry.getValue()))
                    .collect(Collectors.joining(",")) + "}";
        }
        if (value instanceof List<?> values) {
            return "[" + values.stream().map(EmailJsonCanonicalizer::phpJson).collect(Collectors.joining(",")) + "]";
        }
        String text = value.toString();
        StringBuilder encoded = new StringBuilder("\"");
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            switch (codePoint) {
                case '"' -> encoded.append("\\\"");
                case '\\' -> encoded.append("\\\\");
                case '/' -> encoded.append("\\/");
                case '\b' -> encoded.append("\\b");
                case '\f' -> encoded.append("\\f");
                case '\n' -> encoded.append("\\n");
                case '\r' -> encoded.append("\\r");
                case '\t' -> encoded.append("\\t");
                default -> {
                    if (codePoint < 0x20 || codePoint > 0x7e) {
                        char[] chars = Character.toChars(codePoint);
                        for (char character : chars) {
                            encoded.append(String.format("\\u%04x", (int) character));
                        }
                    } else {
                        encoded.append((char) codePoint);
                    }
                }
            }
        }
        return encoded.append('"').toString();
    }

    static Object jsonValue(JsonNode value) {
        if (value.isArray()) {
            List<Object> items = new ArrayList<>();
            value.forEach(item -> items.add(jsonValue(item)));
            return items;
        }
        if (value.isObject()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            value.fields().forEachRemaining(field -> fields.put(field.getKey(), jsonValue(field.getValue())));
            return fields;
        }
        if (value.isTextual()) return value.textValue();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isNull()) return null;
        return value.numberValue();
    }
}
