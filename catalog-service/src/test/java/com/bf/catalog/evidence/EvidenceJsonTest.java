package com.bf.catalog.evidence;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class EvidenceJsonTest {
    @Test void canonicalSortAndEscapesMatchLiteralGoldenVector(){
        var n=EvidenceJson.parse("{\"z\":1,\"a\":\"\\n\\\"\\u00e9\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(EvidenceJson.canonical(n)).isEqualTo("{\"a\":\"\\n\\\"é\",\"z\":1}");
        // SHA-256 computed independently with Python hashlib, not this codec.
        assertThat(EvidenceJson.hash("CATALOG_EVIDENCE","{}")).isEqualTo("b1232e8cc87c9f9d0f9b4b1e66033c2e74b0e55634ae215c5f427248c2b069b5");
    }
    @Test void rejectsFloatingDuplicateKeysTrailingTokensAndLargeLeaves(){
        for(String json:new String[]{"{\"a\":1.0}","{\"a\":1,\"a\":2}","{} {}","{\"a\":\""+"x".repeat(1025)+"\"}"})
            assertThatThrownBy(()->EvidenceJson.parse(json.getBytes(StandardCharsets.UTF_8))).isInstanceOf(EvidenceFailure.class);
    }
    @Test void rejectsNoncanonicalUuidAndUnpairedSurrogate(){
        assertThatThrownBy(()->EvidenceJson.uuid("ABCDEF00-0000-0000-0000-000000000000")).isInstanceOf(EvidenceFailure.class);
        assertThatThrownBy(()->EvidenceJson.canonical(EvidenceJson.object().put("x","\ud800"))).isInstanceOf(EvidenceFailure.class);
    }
    @Test void rejectsByteNodeAndDepthBudgetsWithoutTruncation(){
        assertThatThrownBy(()->EvidenceJson.parse(new byte[EvidenceJson.MAX_BYTES+1])).isInstanceOfSatisfying(EvidenceFailure.class,e->assertThat(e.code).isEqualTo("RESOURCE_LIMIT"));
        var n=EvidenceJson.object();var a=n.putArray("a");for(int i=0;i<4096;i++)a.add(i);
        assertThatThrownBy(()->EvidenceJson.canonical(n)).isInstanceOfSatisfying(EvidenceFailure.class,e->assertThat(e.code).isEqualTo("RESOURCE_LIMIT"));
        assertThatThrownBy(()->EvidenceJson.parse(("{\"a\":"+"[".repeat(18)+"0"+"]".repeat(18)+"}").getBytes(StandardCharsets.UTF_8))).isInstanceOf(EvidenceFailure.class);
    }
}
