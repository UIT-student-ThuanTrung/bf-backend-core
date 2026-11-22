package com.bf.catalog.evidence;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static com.bf.catalog.evidence.EvidenceJson.*;

@Service
public class EvidenceService {
    public record Receipt(Map<String,Object> data,String etag,boolean created) {}
    private final JdbcTemplate jdbc;
    private final EvidenceSettings settings;
    private final EvidenceGraphReader graph;
    private final DataSourceTransactionManager manager;
    @org.springframework.beans.factory.annotation.Autowired
    public EvidenceService(JdbcTemplate jdbc,EvidenceSettings settings){this(jdbc,settings,new EvidenceGraphReader(jdbc));}
    public EvidenceService(JdbcTemplate jdbc,EvidenceSettings settings,EvidenceGraphReader graph){
        this.jdbc=jdbc;this.settings=settings;this.graph=graph;this.manager=new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource()));
    }
    private <T>T tx(EvidenceSettings.Scope scope,boolean rr,Supplier<T> action){
        var tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(rr?TransactionDefinition.ISOLATION_REPEATABLE_READ:TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx.execute(status->{
            jdbc.queryForObject("select set_config('bf.evidence_tenant',?,true)",String.class,scope.tenantId().toString());
            jdbc.queryForObject("select set_config('bf.evidence_branch',?,true)",String.class,scope.branchId().toString());return action.get();
        });
    }
    private <T>T storage(Supplier<T> action){
        // Absent budget means one initial attempt, no automatic retries. Never borrow consumption retry policy.
        int attempts=settings.storageAttempts()==null?1:settings.storageAttempts();
        if(attempts<1)throw new EvidenceFailure(503,"RETRYABLE_STORAGE_FAILURE");
        for(int i=0;i<attempts;i++)try{return action.get();}catch(DataAccessException e){
            String state=null;for(Throwable c=e;c!=null;c=c.getCause())if(c instanceof java.sql.SQLException q){state=q.getSQLState();break;}
            if(!Set.of("40001","40P01","23505").contains(state==null?"":state)||i==attempts-1)throw new EvidenceFailure(503,"RETRYABLE_STORAGE_FAILURE");
        }
        throw new EvidenceFailure(503,"RETRYABLE_STORAGE_FAILURE");
    }
    private ObjectNode scope(EvidenceSettings.Scope s){return object().put("tenantId",s.tenantId().toString()).put("branchId",s.branchId().toString());}
    private String request(EvidenceSettings.Scope s,String path,ObjectNode body,String etag){
        var n=object();n.put("method","POST");n.put("path",path);n.set("scope",scope(s));n.set("body",body);if(etag!=null)n.put("ifMatch",etag);return canonical(n);
    }
    private Receipt receipt(Map<String,Object> row,String prefix,boolean created){
        String bytes=(String)row.get("canonical_json"),digest=(String)row.get("digest");
        var payload=stored(bytes);
        if(!hash(prefix.equals("ce1")?"CATALOG_EVIDENCE":"CATALOG_CLAIM",bytes).equals(digest))throw new IllegalStateException("Stored evidence digest mismatch");
        payload.put("canonicalJson",bytes);payload.put("digest",digest);return new Receipt(wire(payload),'"'+prefix+":"+digest+'"',created);
    }
    private Receipt evidence(EvidenceSettings.Scope s,UUID id,boolean created){
        var rows=jdbc.queryForList("select canonical_json,digest from catalog_owner_evidence where tenant_id=? and branch_id=? and evidence_id=?",s.tenantId(),s.branchId(),id);
        if(rows.isEmpty())throw new EvidenceFailure(404,"EVIDENCE_NOT_FOUND");return receipt(rows.getFirst(),"ce1",created);
    }
    public Receipt get(EvidenceSettings.Scope s,UUID id){return storage(()->tx(s,false,()->evidence(s,id,false)));}
    public Receipt getClaim(EvidenceSettings.Scope s,UUID evidence,UUID request){return storage(()->tx(s,false,()->{
        var rows=jdbc.queryForList("select canonical_json,digest from catalog_evidence_claims where tenant_id=? and branch_id=? and evidence_id=? and claim_request_id=?",s.tenantId(),s.branchId(),evidence,request);
        if(rows.isEmpty())throw new EvidenceFailure(404,"EVIDENCE_NOT_FOUND");return receipt(rows.getFirst(),"cc1",false);
    }));}
    public Receipt capture(EvidenceSettings.Scope s,ObjectNode input){
        fields(input,"schemaVersion","requestId","bindingRequestId","orderId","sendPartId","variantId","quantity","selectedOptionItemIds");version(input);
        UUID request=id(input,"requestId"),binding=id(input,"bindingRequestId"),order=id(input,"orderId"),part=id(input,"sendPartId"),variant=id(input,"variantId");
        if(!input.path("quantity").isIntegralNumber()||!input.path("quantity").canConvertToInt()||input.path("quantity").intValue()<1||!input.path("selectedOptionItemIds").isArray())throw new EvidenceFailure(400,"INVALID_SCHEMA");
        var selected=new TreeSet<UUID>(Comparator.comparing(UUID::toString));
        for(var value:input.path("selectedOptionItemIds")){
            if(!value.isTextual())throw new EvidenceFailure(400,"INVALID_SCHEMA");if(!selected.add(uuid(value.textValue())))throw new EvidenceFailure(400,"DUPLICATE_SELECTION");
        }
        var normalized=input.deepCopy();var array=normalized.putArray("selectedOptionItemIds");selected.forEach(i->array.add(i.toString()));
        String canonicalRequest=request(s,EvidenceSecurity.ROOT,normalized,null),requestHash=hash("CATALOG_CAPTURE_REQUEST",canonicalRequest);
        storage(()->tx(s,false,()->{
            jdbc.update("insert into catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request) values(?,?,?,?,?) on conflict do nothing",s.tenantId(),s.branchId(),request,requestHash,canonicalRequest);
            var r=ledger(s,request,false);matching(r,requestHash);return true;
        }));
        try{return storage(()->tx(s,true,()->{
            var ledger=ledger(s,request,true);matching(ledger,requestHash);
            var old=outcome(s,ledger);if(old!=null)return old;
            Instant at=jdbc.queryForObject("select transaction_timestamp()",Timestamp.class).toInstant();
            var admission=settings.admission(s,at);Instant expires;
            try{expires=at.plus(admission.admissionWindow());if(expires.getEpochSecond()>253402300799L)throw new ArithmeticException();}
            catch(Exception e){throw new EvidenceFailure(503,"EVIDENCE_ADMISSION_UNCONFIGURED");}
            var owner=graph.read(s.tenantId(),variant,selected);UUID evidence=UUID.randomUUID();
            var payload=object();payload.put("schemaVersion",1);payload.put("canonicalizationRevision","BF_US18_CANON_V2");payload.put("evidenceId",evidence.toString());payload.put("revision","1");payload.set("scope",scope(s));
            payload.put("requestId",request.toString());payload.put("requestHash",requestHash);
            var purpose=normalized.deepCopy();purpose.remove(List.of("schemaVersion","requestId"));payload.set("purpose",purpose);
            payload.put("capturedAt",time(at));payload.put("expiresAt",time(expires));payload.put("admissionPolicyRevision",admission.revision());payload.put("admissionApprovalReference",admission.approvalReference());payload.set("ownerGraph",owner);
            String bytes=canonical(payload),digest=hash("CATALOG_EVIDENCE",bytes);
            jdbc.update("insert into catalog_owner_evidence(tenant_id,branch_id,evidence_id,request_id,binding_request_id,order_id,send_part_id,digest,canonical_json,captured_at,expires_at) values(?,?,?,?,?,?,?,?,?,?,?)",
                s.tenantId(),s.branchId(),evidence,request,binding,order,part,digest,bytes,Timestamp.from(at),Timestamp.from(expires));
            jdbc.update("update catalog_evidence_requests set state='CAPTURED',evidence_id=? where tenant_id=? and branch_id=? and request_id=?",evidence,s.tenantId(),s.branchId(),request);
            audit(s,request,"CAPTURED");return evidence(s,evidence,true);
        }));}catch(EvidenceFailure rejected){
            if(rejected.status>=500)throw rejected;
            storage(()->tx(s,false,()->{
                int changed=jdbc.update("update catalog_evidence_requests set state='REJECTED',error_code=?,error_status=? where tenant_id=? and branch_id=? and request_id=? and state='RECEIVED'",rejected.code,rejected.status,s.tenantId(),s.branchId(),request);
                if(changed==1)audit(s,request,"REJECTED");return true;
            }));
            return storage(()->tx(s,false,()->{var result=outcome(s,ledger(s,request,false));if(result!=null)return result;throw rejected;}));
        }
    }
    private Map<String,Object> ledger(EvidenceSettings.Scope s,UUID id,boolean lock){
        return jdbc.queryForMap("select * from catalog_evidence_requests where tenant_id=? and branch_id=? and request_id=?"+(lock?" for update":""),s.tenantId(),s.branchId(),id);
    }
    private void matching(Map<String,Object> row,String hash){if(!hash.equals(row.get("request_hash")))throw new EvidenceFailure(409,"REQUEST_HASH_CONFLICT");}
    private Receipt outcome(EvidenceSettings.Scope s,Map<String,Object> row){
        if("CAPTURED".equals(row.get("state")))return evidence(s,(UUID)row.get("evidence_id"),false);
        if("REJECTED".equals(row.get("state")))throw new EvidenceFailure(((Number)row.get("error_status")).intValue(),(String)row.get("error_code"));return null;
    }
    private void audit(EvidenceSettings.Scope s,UUID request,String action){
        var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        var who=auth!=null&&auth.getPrincipal() instanceof EvidenceSecurity.Principal p?p:null;
        jdbc.update("insert into catalog_evidence_audit(tenant_id,branch_id,audit_id,request_id,action,principal_id,credential_id,grant_revision) values(?,?,?,?,?,?,?,?)",
            s.tenantId(),s.branchId(),UUID.randomUUID(),request,action,who==null?null:who.principalId(),who==null?null:who.credentialId(),who==null?null:who.grantRevision());
    }
    public Receipt claim(EvidenceSettings.Scope s,UUID evidence,ObjectNode input,String etag){
        fields(input,"schemaVersion","claimRequestId","bindingRequestId","orderId","sendPartId","evidenceDigest","bindingContentDigest");version(input);
        UUID request=id(input,"claimRequestId"),binding=id(input,"bindingRequestId"),order=id(input,"orderId"),part=id(input,"sendPartId");
        String expected=digest(input,"evidenceDigest"),bindingDigest=digest(input,"bindingContentDigest");
        if(etag==null)throw new EvidenceFailure(428,"IF_MATCH_REQUIRED");if(!etag.matches("\"ce1:[0-9a-f]{64}\""))throw new EvidenceFailure(400,"INVALID_SCHEMA");
        String canonicalRequest=request(s,EvidenceSecurity.ROOT+"/"+evidence+"/binding-claims",input,etag),requestHash=hash("CATALOG_CLAIM_REQUEST",canonicalRequest);
        return storage(()->tx(s,false,()->{
            var prior=jdbc.queryForList("select * from catalog_evidence_claims where tenant_id=? and branch_id=? and claim_request_id=?",s.tenantId(),s.branchId(),request);
            if(!prior.isEmpty()){matching(prior.getFirst(),requestHash);return receipt(prior.getFirst(),"cc1",false);}
            var evidenceRows=jdbc.queryForList("select * from catalog_owner_evidence where tenant_id=? and branch_id=? and evidence_id=?",s.tenantId(),s.branchId(),evidence);
            if(evidenceRows.isEmpty())throw new EvidenceFailure(404,"EVIDENCE_NOT_FOUND");var e=evidenceRows.getFirst();
            // Lock the parent request, whose UPDATE privilege is already needed for transitions.
            // FOR UPDATE on immutable evidence would require an otherwise unnecessary UPDATE grant.
            ledger(s,(UUID)e.get("request_id"),true);
            // After the lock, a concurrent retry may already have committed this same request.
            prior=jdbc.queryForList("select * from catalog_evidence_claims where tenant_id=? and branch_id=? and claim_request_id=?",s.tenantId(),s.branchId(),request);
            if(!prior.isEmpty()){matching(prior.getFirst(),requestHash);return receipt(prior.getFirst(),"cc1",false);}
            if(!etag.equals('"'+"ce1:"+e.get("digest")+'"')||!expected.equals(e.get("digest")))throw new EvidenceFailure(412,"EVIDENCE_ETAG_MISMATCH");
            if(!binding.equals(e.get("binding_request_id"))||!order.equals(e.get("order_id"))||!part.equals(e.get("send_part_id")))throw new EvidenceFailure(409,"BINDING_CONTENT_CONFLICT");
            var existing=jdbc.queryForList("select claim_request_id from catalog_evidence_claims where tenant_id=? and branch_id=? and order_id=? and send_part_id=?",s.tenantId(),s.branchId(),order,part);
            if(!existing.isEmpty())throw new EvidenceFailure(409,"PURPOSE_ALREADY_CLAIMED");
            Instant at=jdbc.queryForObject("select clock_timestamp()",Timestamp.class).toInstant();
            if(!at.isBefore(((Timestamp)e.get("expires_at")).toInstant()))throw new EvidenceFailure(409,"EVIDENCE_ADMISSION_EXPIRED");
            UUID claim=UUID.randomUUID();var p=input.deepCopy();p.put("claimId",claim.toString());p.put("evidenceId",evidence.toString());p.put("requestHash",requestHash);p.set("scope",scope(s));p.put("claimedAt",time(at));p.put("canonicalizationRevision","BF_US18_CANON_V2");
            String bytes=canonical(p),digest=hash("CATALOG_CLAIM",bytes);
            jdbc.update("insert into catalog_evidence_claims(tenant_id,branch_id,claim_request_id,claim_id,evidence_id,request_hash,canonical_request,binding_request_id,order_id,send_part_id,binding_content_digest,digest,canonical_json,claimed_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                s.tenantId(),s.branchId(),request,claim,evidence,requestHash,canonicalRequest,binding,order,part,bindingDigest,digest,bytes,Timestamp.from(at));
            audit(s,(UUID)e.get("request_id"),"CLAIMED");return receipt(Map.of("canonical_json",bytes,"digest",digest),"cc1",true);
        }));
    }
}
