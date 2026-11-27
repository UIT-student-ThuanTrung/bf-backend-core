package com.bf.table.security;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessVerificationClientTest {
    String token="synthetic-credential",method="GET",path="/topic/tenants/qa/branches/qa/tables";
    String digest(){return AccessVerificationClient.digest(token);}
    String context(){return AccessVerificationClient.digest(method+"\n"+path+"\nTABLE");}
    @Test void exactFreshDecisionIsAccepted(){AccessVerificationClient.acceptDecision(digest(),context(),500,token,method,path,10);}
    @Test void spoofedCredentialBindingIsDenied(){assertThatThrownBy(()->AccessVerificationClient.acceptDecision("wrong",context(),500,token,method,path,10)).isInstanceOf(AccessVerificationClient.Denied.class);}
    @Test void spoofedContextBindingIsDenied(){assertThatThrownBy(()->AccessVerificationClient.acceptDecision(digest(),"wrong",500,token,method,path,10)).isInstanceOf(AccessVerificationClient.Denied.class);}
    @Test void queueWaitCannotExtendAdmissionDeadline(){assertThatThrownBy(()->AccessVerificationClient.acceptDecision(digest(),context(),400,token,method,path,400)).isInstanceOf(AccessVerificationClient.Denied.class);}
    @Test void dependencyDeadlineCannotBecomePositiveCache(){assertThatThrownBy(()->AccessVerificationClient.acceptDecision(digest(),context(),1000,token,method,path,750)).isInstanceOf(AccessVerificationClient.Denied.class);}
    @Test void oversizedOrEmptyValidityIsDenied(){for(long value:new long[]{0,-1,1001})assertThatThrownBy(()->AccessVerificationClient.acceptDecision(digest(),context(),value,token,method,path,0)).isInstanceOf(AccessVerificationClient.Denied.class);}
}
