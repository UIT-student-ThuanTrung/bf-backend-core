package com.bf.catalog.evidence;

import java.time.*;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@ConfigurationProperties("catalog.evidence")
public record EvidenceSettings(List<Grant> grants,List<Admission> admissions,Integer storageAttempts) {
    public record Scope(UUID tenantId,UUID branchId) {}
    public record Grant(String credentialId,UUID principalId,String secret,List<String> actions,List<Scope> allowedScopes,String revision,boolean enabled) {
        @Override public String toString(){return "Grant[credentialId="+credentialId+", secret=<redacted>]";}
    }
    public record Admission(UUID tenantId,UUID branchId,String revision,String approvalReference,Instant effectiveFrom,Duration admissionWindow,boolean approved) {}
    public Admission admission(Scope scope,Instant now){
        var matches=admissions==null?List.<Admission>of():admissions.stream().filter(a->scope.tenantId().equals(a.tenantId())&&scope.branchId().equals(a.branchId())).toList();
        if(matches.size()!=1)throw new EvidenceFailure(503,"EVIDENCE_ADMISSION_UNCONFIGURED");
        var a=matches.getFirst();
        if(!a.approved()||a.revision()==null||!a.revision().matches("[1-9][0-9]{0,18}")||a.approvalReference()==null||a.approvalReference().isBlank()
           ||a.approvalReference().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>1024
           ||a.effectiveFrom()==null||a.effectiveFrom().isAfter(now)||a.admissionWindow()==null||a.admissionWindow().isNegative()||a.admissionWindow().isZero()
           ||a.admissionWindow().getNano()%1000!=0)throw new EvidenceFailure(503,"EVIDENCE_ADMISSION_UNCONFIGURED");
        try{if(new java.math.BigInteger(a.revision()).bitLength()>63)throw new ArithmeticException();now.plus(a.admissionWindow());}
        catch(Exception e){throw new EvidenceFailure(503,"EVIDENCE_ADMISSION_UNCONFIGURED");}return a;
    }
    @Configuration(proxyBeanMethods=false)
    @EnableConfigurationProperties(EvidenceSettings.class)
    static class Registration {}
}
