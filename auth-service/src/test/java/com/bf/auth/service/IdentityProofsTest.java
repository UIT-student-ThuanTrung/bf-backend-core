package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.exception.IdentityOperationException;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentityProofsTest {
    final IdentityProofs proofs = new IdentityProofs();
    @Test void opaqueProofsHaveFullLengthAndDoNotCollideInSample() {
        var set = new HashSet<String>();
        for (int i=0;i<1000;i++) { String p = proofs.issue(); assertThat(p).hasSize(43); set.add(p); }
        assertThat(set).hasSize(1000);
    }
    @Test void fingerprintsBindPasswordFieldsAndProofWithoutPersistingThem() {
        String proof=proofs.issue(); UUID actor=UUID.randomUUID();
        var a = new CreateStoreRequest(actor,"ab","cdef","fixture-password");
        String fingerprint=proofs.fingerprint(proof,a);
        assertThat(fingerprint).hasSize(64).doesNotContain(a.password(),proof);
        assertThat(proofs.same(fingerprint,proofs.fingerprint(proof,a))).isTrue();
        assertThat(proofs.same(fingerprint,proofs.fingerprint(proof,
                new CreateStoreRequest(actor,"a","bcdef","fixture-password")))).isFalse();
        assertThat(proofs.same(fingerprint,proofs.fingerprint(proof,
                new CreateStoreRequest(actor,"ab","cdef","other-password")))).isFalse();
        assertThat(proofs.same(fingerprint,proofs.fingerprint(proofs.issue(),a))).isFalse();
        assertThat(a.toString()).doesNotContain(a.password());
    }
    @Test void invalidAndLegacyProofFormatsFailClosed() {
        for(String p : new String[]{"",UUID.randomUUID().toString(),"x".repeat(200),"!".repeat(43)}) {
            assertThatThrownBy(() -> proofs.hash(p)).isInstanceOf(IdentityOperationException.class);
        }
        assertThatThrownBy(() -> proofs.hash(null)).isInstanceOf(IdentityOperationException.class);
    }
}
