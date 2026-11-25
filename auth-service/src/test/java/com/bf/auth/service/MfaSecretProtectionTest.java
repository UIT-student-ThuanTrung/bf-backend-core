package com.bf.auth.service;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.impl.TotpServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MfaSecretProtectionTest {
    @TempDir Path directory;
    String key() { byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);return Base64.getEncoder().encodeToString(bytes); }
    void keys(Path path,String active,Map<String,String> keys)throws Exception {
        Files.writeString(path,new ObjectMapper().writeValueAsString(Map.of("activeKeyId",active,"keys",keys)));
    }
    @Test void encryptionIsRandomizedBoundToAccountPurposeAndTamperEvident()throws Exception {
        Path path=directory.resolve("keys.json");keys(path,"first",Map.of("first",key()));
        var crypto=new MfaSecretProtection(path.toString());UUID actor=UUID.randomUUID();
        String secret=new TotpServiceImpl().generateSecret();
        String one=crypto.encrypt(actor,"ACTIVE",secret),two=crypto.encrypt(actor,"ACTIVE",secret);
        assertThat(one.equals(two)).isFalse();assertThat(one.contains(secret)).isFalse();
        assertThat(crypto.decrypt(actor,"ACTIVE",one).equals(secret)).isTrue();
        assertThatThrownBy(()->crypto.decrypt(UUID.randomUUID(),"ACTIVE",one)).isInstanceOf(IdentityOperationException.class);
        assertThatThrownBy(()->crypto.decrypt(actor,"PENDING",one)).isInstanceOf(IdentityOperationException.class);
        String changed=one.substring(0,one.length()-2)+(one.charAt(one.length()-2)=='A' ? "B" : "A")+one.charAt(one.length()-1);
        assertThatThrownBy(()->crypto.decrypt(actor,"ACTIVE",changed)).isInstanceOf(IdentityOperationException.class);
    }
    @Test void rotationRetainsOldReadsWithoutFallbackToUnknownOrMissingKeys()throws Exception {
        Path path=directory.resolve("keys.json");String first=key(),next=key();
        keys(path,"first",Map.of("first",first));
        var crypto=new MfaSecretProtection(path.toString());UUID actor=UUID.randomUUID();
        String secret=new TotpServiceImpl().generateSecret(),old=crypto.encrypt(actor,"ACTIVE",secret);
        keys(path,"next",Map.of("first",first,"next",next));
        assertThat(crypto.decrypt(actor,"ACTIVE",old).equals(secret)).isTrue();
        assertThat(crypto.encrypt(actor,"ACTIVE",secret)).startsWith("v1.next.");
        keys(path,"next",Map.of("next",next));
        assertThatThrownBy(()->crypto.decrypt(actor,"ACTIVE",old)).isInstanceOf(IdentityOperationException.class);
        Files.delete(path);
        assertThatThrownBy(()->crypto.encrypt(actor,"ACTIVE",secret)).isInstanceOf(IdentityOperationException.class);
        assertThatThrownBy(()->new MfaSecretProtection("").encrypt(actor,"ACTIVE",secret)).isInstanceOf(IdentityOperationException.class);
    }
    @Test void corruptKeysetsFailClosedWithoutExposingTheirContents()throws Exception {
        Path path=directory.resolve("keys.json");String canary=new IdentityProofs().issue();
        Files.writeString(path,canary);
        assertThatThrownBy(()->new MfaSecretProtection(path.toString()).encrypt(UUID.randomUUID(),"ACTIVE",canary))
                .isInstanceOfSatisfying(IdentityOperationException.class,e->assertThat(e.getMessage().contains(canary)).isFalse());
    }
}
