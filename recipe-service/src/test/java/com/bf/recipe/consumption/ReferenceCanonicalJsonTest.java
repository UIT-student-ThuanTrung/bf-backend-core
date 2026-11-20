package com.bf.recipe.consumption;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReferenceCanonicalJsonTest {
    final ObjectMapper mapper = new ObjectMapper();
    @Test void goldenCanonicalBytesMatchIndependentSha256Vector() throws Exception {
        var value = mapper.readTree("{\"z\":2,\"n\":null,\"b\":true,\"a\":\"\\b\\n\\u0001\"}");
        String canonical = ReferenceCanonicalJson.encode(value);
        assertThat(canonical).isEqualTo("{\"a\":\"\\b\\n\\u0001\",\"b\":true,\"n\":null,\"z\":2}");
        // Independent hashlib vector from the approved UTF-8 domain prefix and exact bytes.
        assertThat(ReferenceCanonicalJson.digest(canonical)).isEqualTo("8e9edd6690304582adcca0d70a1ad9ee0faf2f7ef5f81c8dafc98d0384a9033e");
    }
    @Test void unicodeIsPreservedAndKeysFollowUtf16Order() {
        var value = mapper.createObjectNode(); value.put("\uE000", "e"); value.put("\uD83D\uDE00", "😀");
        assertThat(ReferenceCanonicalJson.encode(value)).isEqualTo("{\"😀\":\"😀\",\"\uE000\":\"e\"}");
        var invalid = mapper.createObjectNode().put("a", "\uD800");
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(invalid)).isInstanceOf(ReferenceFailure.class);
    }
    @Test void refusesUnsafeNumbersStringsAndExcessiveTreeDepth() {
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(DoubleNode.valueOf(.5))).isInstanceOf(ReferenceFailure.class);
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(LongNode.valueOf(Long.MAX_VALUE))).isInstanceOf(ReferenceFailure.class);
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(TextNode.valueOf("x".repeat(1025)))).isInstanceOf(ReferenceFailure.class);
        var root = mapper.createArrayNode(); var child = root;
        for (int i = 0; i < 17; i++) { var next = mapper.createArrayNode(); child.add(next); child = next; }
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(root)).isInstanceOf(ReferenceFailure.class);
    }
    @Test void collectionBudgetIsNotBypassedByTinyElements() {
        var array = mapper.createArrayNode(); for (int i = 0; i < 4096; i++) array.add(0);
        assertThatThrownBy(() -> ReferenceCanonicalJson.encode(array)).isInstanceOf(ReferenceFailure.class);
    }
}
