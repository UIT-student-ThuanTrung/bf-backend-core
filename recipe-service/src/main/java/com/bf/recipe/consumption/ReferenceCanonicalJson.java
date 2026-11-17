package com.bf.recipe.consumption;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static com.bf.recipe.consumption.ReferenceFailure.Code.*;

/** Restricted JCS string/null/boolean/INT profile; decimals/rationals are normalized strings before encoding. */
final class ReferenceCanonicalJson {
    static final int MAX_BYTES = 1024 * 1024;
    private final StringBuilder output = new StringBuilder();
    private int elements;
    private ReferenceCanonicalJson() {}

    static String encode(JsonNode node) {
        var encoder = new ReferenceCanonicalJson(); encoder.node(node, 0);
        String result = encoder.output.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) fail(REFERENCE_RESOURCE_LIMIT);
        return result;
    }

    static String digest(String canonicalJson) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update("BF:US18:BINDING:2\n".getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private void node(JsonNode value, int depth) {
        if (value == null || depth > 16 || ++elements > 4096) fail(REFERENCE_RESOURCE_LIMIT);
        if (value.isObject()) {
            append("{"); var fields = new TreeMap<String, JsonNode>();
            value.properties().forEach(e -> fields.put(e.getKey(), e.getValue()));
            boolean first = true;
            for (var entry : fields.entrySet()) {
                if (!first) append(","); first = false;
                string(entry.getKey()); append(":"); node(entry.getValue(), depth + 1);
            }
            append("}");
        } else if (value.isArray()) {
            append("["); boolean first = true;
            for (var element : value) { if (!first) append(","); first = false; node(element, depth + 1); }
            append("]");
        } else if (value.isTextual()) string(value.textValue());
        else if (value.isNull()) append("null");
        else if (value.isBoolean()) append(value.booleanValue() ? "true" : "false");
        else if (value.isIntegralNumber() && value.canConvertToInt()) append(value.asText());
        else fail(INVALID_REFERENCE); // Never serialize a floating-point or unsafe large JSON number.
    }

    private void string(String value) {
        if (value.length() > 1024 || value.getBytes(StandardCharsets.UTF_8).length > 1024) fail(REFERENCE_RESOURCE_LIMIT);
        append("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) fail(INVALID_REFERENCE);
                append(value.substring(i, i + 2)); i++; continue;
            }
            if (Character.isLowSurrogate(c)) fail(INVALID_REFERENCE);
            switch (c) {
                case '"' -> append("\\\""); case '\\' -> append("\\\\");
                case '\b' -> append("\\b"); case '\t' -> append("\\t"); case '\n' -> append("\\n");
                case '\f' -> append("\\f"); case '\r' -> append("\\r");
                default -> { if (c < 0x20) append(String.format(Locale.ROOT, "\\u%04x", (int) c)); else append(String.valueOf(c)); }
            }
        }
        append("\"");
    }

    private void append(String value) {
        if ((long) output.length() + value.length() > MAX_BYTES) fail(REFERENCE_RESOURCE_LIMIT);
        output.append(value);
    }
    private static void fail(ReferenceFailure.Code code) { throw new ReferenceFailure(code); }
}
