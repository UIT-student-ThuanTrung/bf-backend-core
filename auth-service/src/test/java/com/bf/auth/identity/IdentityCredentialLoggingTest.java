package com.bf.auth.identity;

import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.service.impl.TotpServiceImpl;
import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.IdentityProofs;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bf.common.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class IdentityCredentialLoggingTest {
    @Test void issuanceDtoAndSubmittedRequestRedactTheirDiagnosticRepresentation() throws Exception {
        String proof=new IdentityProofs().issue(),password=new IdentityProofs().issue();
        var submitted=new CreateStoreRequest(UUID.randomUUID(),"Store","store-code",password);
        var issued=new RegisterAccountResponse(submitted.userId(),"Owner","0901234567","fixture@example.invalid",
                UserStatus.PENDING_STORE,Instant.now(),proof,Instant.now().plusSeconds(1800));
        assertThat(submitted.toString()+issued).doesNotContain(proof,password);
        // Public errors contain reason codes, never a submitted credential or an internal cause.
        var error=new IdentityOperationException(401,"INVALID_IDENTITY_PROOF");
        String json=new ObjectMapper().findAndRegisterModules().writeValueAsString(ApiResponse.error(error.status(),error.getMessage(),Map.of("reason",error.reason())));
        assertThat(json).doesNotContain(proof,password).contains("INVALID_IDENTITY_PROOF");
    }
    @Test void mfaCredentialsAreNotIncludedInDiagnosticDtoFormatting() {
        String token=new IdentityProofs().issue(),secret=new TotpServiceImpl().generateSecret();
        String otp="123456";
        String diagnostics=new PlatformLoginRequest("fixture",token).toString()
                +new Setup2FaRequest(token)
                +new Enable2FaRequest(token,otp)
                +new Verify2FaRequest(token,otp)
                +new PlatformLoginResponse(true,true,token,"QA")
                +new Setup2FaResponse(secret,"otpauth://fixture?secret="+secret)
                +new PlatformAuthTokenResponse(token,"Bearer",300,null);
        assertThat(diagnostics.contains(token)||diagnostics.contains(secret)||diagnostics.contains(otp)).isFalse();
    }
}
