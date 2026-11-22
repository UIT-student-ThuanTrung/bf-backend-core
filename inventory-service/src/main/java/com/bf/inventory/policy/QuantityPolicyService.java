package com.bf.inventory.policy;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.consumption.ConsumptionEffectPlanner.Rational;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import static com.bf.inventory.policy.QuantityPolicyModels.*;

/** Policy management only: approval neither assigns a branch nor authorizes stock writes. */
@Service
@Transactional
public class QuantityPolicyService {
    private final InventoryRepository repo;
    private final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    public QuantityPolicyService(InventoryRepository repo) { this.repo=repo; }
    private void scope(InventoryIdentity who, boolean approve) {
        if(who==null) fail(401,"POLICY_AUTH_REQUIRED");
        if(who.tenantId()==null || who.branchId()==null || who.userId()==null || who.role()==null
                || !(approve?Set.of("OWNER"):Set.of("OWNER","MANAGER")).contains(who.role()))
            fail(403,"POLICY_PERMISSION_REQUIRED");
        repo.scope(who);
    }
    private void key(String key) {
        if(key==null || key.isBlank() || key.length()>100) fail(400,"POLICY_OPERATION_KEY_INVALID");
    }
    private String hash(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(json.writeValueAsString(value).getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private String requestHash(InventoryIdentity who,String action,Object request) {
        return hash(java.util.List.of("BF:US18:POLICY_MANAGEMENT:1",who.tenantId(),who.branchId(),who.userId(),action,request));
    }
    private View replay(InventoryIdentity who,String key,String hash) {
        var rows=repo.jdbc().query("select request_hash,response_json from inventory_quantity_policy_operations where tenant_id=? and branch_id=? and operation_key=?",
                (r,n)->new String[]{r.getString(1),r.getString(2)},who.tenantId(),who.branchId(),key);
        if(rows.isEmpty()) return null;
        if(!rows.getFirst()[0].equals(hash)) fail(409,"POLICY_OPERATION_CONFLICT");
        return json.readValue(rows.getFirst()[1],View.class);
    }
    private Result save(InventoryIdentity who,String key,String hash,View view,String action,String reason) {
        repo.jdbc().update("insert into inventory_quantity_policy_audit(tenant_id,branch_id,proposal_id,version,actor_id,action,reason) values (?,?,?,?,?,?,?)",
                who.tenantId(),who.branchId(),view.proposalId(),view.version(),who.userId(),action,reason);
        repo.jdbc().update("insert into inventory_quantity_policy_operations values (?,?,?,?,?)",
                who.tenantId(),who.branchId(),key,hash,json.writeValueAsString(view));
        return new Result(view,false);
    }
    public Result create(InventoryIdentity who,String key,Proposal input) {
        scope(who,false); key(key);
        if(input==null || input.ingredientId()==null) fail(400,"POLICY_INVALID_REQUEST");
        String fingerprint=requestHash(who,"CREATE",input);
        repo.lockBranch(who);
        var old=replay(who,key,fingerprint); if(old!=null) return new Result(old,true);
        var ingredient=repo.get(who.tenantId(),input.ingredientId(),true);
        if(!ingredient.kind().equals("RAW")) fail(422,"POLICY_RAW_ONLY");
        if(!ingredient.baseUnit().equals(input.stockUnit())) fail(409,"POLICY_UNIT_TRANSITION_REQUIRED");
        long milli=validate(input);
        Long previous=repo.jdbc().queryForObject("""
            insert into inventory_quantity_policy_cursors values (?,?,1)
            on conflict(tenant_id,ingredient_id) do update set revision=inventory_quantity_policy_cursors.revision+1
            returning revision
            """,Long.class,who.tenantId(),input.ingredientId());
        UUID id=UUID.randomUUID();
        repo.jdbc().update("""
            insert into inventory_quantity_policy_proposals(tenant_id,branch_id,proposal_id,ingredient_id,policy_revision,
            stock_unit,quantum_num,quantum_den,quantum_milli,rounding_mode,usage_rule,effective_from,proposed_by,reason,content_hash)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,who.tenantId(),who.branchId(),id,input.ingredientId(),previous,input.stockUnit(),input.quantum().numerator(),
                input.quantum().denominator(),milli,input.roundingMode(),input.usageRule().name(),Timestamp.from(input.effectiveFrom()),
                who.userId(),input.reason(),fingerprint);
        return save(who,key,fingerprint,load(who,id),"CREATE",input.reason());
    }
    private long validate(Proposal input) {
        if(input.quantum()==null || input.usageRule()==null || input.reason()==null || input.reason().isBlank()
                || input.reason().length()>500 || input.effectiveFrom()==null) fail(400,"POLICY_INVALID_REQUEST");
        if(!"HALF_UP".equals(input.roundingMode())) fail(422,"POLICY_ROUNDING_UNSUPPORTED");
        if(input.effectiveFrom().isBefore(Instant.now())) fail(409,"POLICY_EFFECTIVE_TIME_INVALID");
        BigInteger n=new BigInteger(input.quantum().numerator()), d=new BigInteger(input.quantum().denominator());
        var units=n.multiply(BigInteger.valueOf(1000)).divideAndRemainder(d);
        if(n.signum()<=0 || units[1].signum()!=0 || units[0].compareTo(new BigInteger("999999999999"))>0)
            fail(422,"QUANTUM_NOT_REPRESENTABLE");
        if(input.usageRule()==UsageRule.WHOLE_STOCK_UNIT && !n.mod(d).equals(BigInteger.ZERO))
            fail(422,"POLICY_WHOLE_QUANTUM_INVALID");
        return units[0].longValueExact();
    }
    public View get(InventoryIdentity who,UUID id) { scope(who,false); return load(who,id); }
    public Result submit(InventoryIdentity who,UUID id,String match,String key) {
        scope(who,false); key(key); repo.lockBranch(who);
        var current=load(who,id); repo.get(who.tenantId(),current.ingredientId(),true);
        String fingerprint=requestHash(who,"SUBMIT",java.util.List.of(id,match==null?"":match));
        var old=replay(who,key,fingerprint); if(old!=null) return new Result(old,true);
        current=load(who,id); version(match,current);
        if(!who.userId().equals(current.proposedBy()) && !who.role().equals("OWNER")) fail(403,"POLICY_PROPOSER_REQUIRED");
        if(!current.status().equals("DRAFT")) fail(409,"POLICY_STATE_CONFLICT");
        repo.jdbc().update("update inventory_quantity_policy_proposals set status='SUBMITTED',version=1 where tenant_id=? and branch_id=? and proposal_id=?",
                who.tenantId(),who.branchId(),id);
        return save(who,key,fingerprint,load(who,id),"SUBMIT",current.reason());
    }
    public Result approve(InventoryIdentity who,UUID id,String match,String key,Approval input) {
        scope(who,true); key(key); repo.lockBranch(who);
        if(input==null || input.reason()==null || input.reason().isBlank() || input.reason().length()>500)
            fail(400,"POLICY_INVALID_REQUEST");
        var current=load(who,id); repo.get(who.tenantId(),current.ingredientId(),true);
        String fingerprint=requestHash(who,"APPROVE",java.util.List.of(id,match==null?"":match,input));
        var old=replay(who,key,fingerprint); if(old!=null) return new Result(old,true);
        current=load(who,id); version(match,current);
        if(!current.status().equals("SUBMITTED")) fail(409,"POLICY_STATE_CONFLICT");
        if(!current.contentHash().equals(input.contentHash())) fail(409,"POLICY_CONTENT_CONFLICT");
        boolean history=repo.jdbc().queryForObject("select exists(select 1 from inventory_ingredient_stock_history where tenant_id=? and ingredient_id=?)",
                Boolean.class,who.tenantId(),current.ingredientId());
        boolean prior=repo.jdbc().queryForObject("select exists(select 1 from inventory_quantity_policy_definitions where tenant_id=? and ingredient_id=?)",
                Boolean.class,who.tenantId(),current.ingredientId());
        if(current.proposedBy().equals(who.userId()) && (history || prior)) fail(403,"SELF_APPROVAL_FORBIDDEN");
        repo.jdbc().update("insert into inventory_quantity_policy_definitions(tenant_id,ingredient_id,policy_revision,branch_id,proposal_id,approved_by,approval_reason) values (?,?,?,?,?,?,?)",
                who.tenantId(),current.ingredientId(),current.policyRevision(),who.branchId(),id,who.userId(),input.reason());
        repo.jdbc().update("update inventory_quantity_policy_proposals set status='APPROVED',version=2 where tenant_id=? and branch_id=? and proposal_id=?",
                who.tenantId(),who.branchId(),id);
        return save(who,key,fingerprint,load(who,id),"APPROVE",input.reason());
    }
    private void version(String match,View current) {
        if(match==null) fail(428,"POLICY_IF_MATCH_REQUIRED");
        if(!match.matches("\"[0-9]+\"")) fail(400,"POLICY_IF_MATCH_INVALID");
        if(!match.equals("\""+current.version()+"\"")) fail(412,"POLICY_STALE_VERSION");
    }
    private View load(InventoryIdentity who,UUID id) {
        var rows=repo.jdbc().query("""
            select p.*,d.approved_by,d.approved_at,d.approval_reason from inventory_quantity_policy_proposals p
            left join inventory_quantity_policy_definitions d on d.tenant_id=p.tenant_id and d.ingredient_id=p.ingredient_id and d.policy_revision=p.policy_revision
            where p.tenant_id=? and p.branch_id=? and p.proposal_id=?
            """,mapper,who.tenantId(),who.branchId(),id);
        if(rows.isEmpty()) fail(404,"POLICY_NOT_FOUND");
        return rows.getFirst();
    }
    private final RowMapper<View> mapper=(r,n)->new View(r.getObject("proposal_id",UUID.class),r.getObject("tenant_id",UUID.class),
            r.getObject("branch_id",UUID.class),r.getObject("ingredient_id",UUID.class),r.getLong("policy_revision"),r.getString("stock_unit"),
            new Rational(r.getString("quantum_num"),r.getString("quantum_den")),r.getString("rounding_mode"),UsageRule.valueOf(r.getString("usage_rule")),
            r.getTimestamp("effective_from").toInstant(),r.getObject("proposed_by",UUID.class),r.getString("reason"),r.getString("content_hash"),r.getString("status"),r.getLong("version"),
            r.getObject("approved_by",UUID.class),r.getTimestamp("approved_at")==null?null:r.getTimestamp("approved_at").toInstant(),r.getString("approval_reason"));
    private static void fail(int status,String code) { throw new InventoryException(status,code,"Quantity policy request rejected"); }
}
