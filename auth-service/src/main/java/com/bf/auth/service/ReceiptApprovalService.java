package com.bf.auth.service;

import com.bf.auth.repository.UserRepository;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.exception.BadRequestException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class ReceiptApprovalService {
    public record Request(@NotNull UUID approverId,@NotBlank @Pattern(regexp="[0-9]{4}") String pin,
        @NotNull UUID targetId,@Pattern(regexp="RECEIPT_PRICE_VARIANCE|RECEIPT_ADJUST") @NotNull String actionType,
        @NotBlank @Pattern(regexp="[a-f0-9]{64}") String fingerprint,@NotBlank @Size(max=500) String reason) {
        @Override public String toString(){return "ReceiptApprovalRequest[PIN REDACTED]";}
    }
    public record Approval(UUID requestId,UUID tenantId,UUID branchId,String actionType,UUID targetId,
        String fingerprint,UUID requestedBy,UUID approvedBy,Instant expiresAt) {}
    public record Result(int status,String message,Approval approval) {}
    public record PinEnrollment(@NotBlank @Size(max=128) String currentCredential,@NotNull @Pattern(regexp="[0-9]{4}") String newPin){
        @Override public String toString(){return "PinEnrollment[CREDENTIALS REDACTED]";}
    }
    private final UserRepository users;private final PasswordEncoder encoder;private final JdbcTemplate jdbc;
    public ReceiptApprovalService(UserRepository users,PasswordEncoder encoder,JdbcTemplate jdbc){this.users=users;this.encoder=encoder;this.jdbc=jdbc;}
    private void scope(){if(Boolean.TRUE.equals(jdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class)))throw new com.bf.auth.exception.ReceiptApprovalUnavailableException();jdbc.queryForObject("select set_config('app.tenant_id',?,true)",String.class,TenantContextHolder.requireTenantId().toString());jdbc.queryForObject("select set_config('app.branch_id',?,true)",String.class,TenantContextHolder.requireBranchId().toString());}
    public Result approve(UUID requester,Request request){
        scope();UUID tenant=TenantContextHolder.requireTenantId(),branch=TenantContextHolder.requireBranchId();
        jdbc.update("insert into receipt_pin_attempts(tenant_id,approver_id) values (?,?) on conflict do nothing",tenant,request.approverId());
        var lock=jdbc.query("select locked_until from receipt_pin_attempts where tenant_id=? and approver_id=? for update",(r,n)->r.getTimestamp(1)==null?Instant.EPOCH:r.getTimestamp(1).toInstant(),tenant,request.approverId()).getFirst();
        if(lock.isAfter(Instant.now()))return new Result(429,"Approval locked for five minutes after three failed PIN attempts",null);
        var manager=users.findById(request.approverId());
        var pinHashes=jdbc.query("select pin_hash from receipt_approver_pins where tenant_id=? and user_id=?",(r,n)->r.getString(1),tenant,request.approverId());
        String pinHash=pinHashes.isEmpty()?manager.map(u->u.getPasswordHash()).orElse(null):pinHashes.getFirst();
        boolean valid=manager.isPresent()&&tenant.equals(manager.get().getTenantId())&&manager.get().getStatus()==UserStatus.ACTIVE
            &&java.util.Set.of("OWNER","MANAGER").contains(manager.get().getRoleCode())&&pinHash!=null&&encoder.matches(request.pin(),pinHash);
        if(!valid){
            jdbc.update("update receipt_pin_attempts set failures=case when locked_until is not null and locked_until<=CURRENT_TIMESTAMP then 1 else failures+1 end,locked_until=case when (case when locked_until is not null and locked_until<=CURRENT_TIMESTAMP then 1 else failures+1 end)>=3 then CURRENT_TIMESTAMP+interval '5 minutes' else null end where tenant_id=? and approver_id=?",tenant,request.approverId());
            return new Result(403,"Invalid approval credentials or permissions",null);
        }
        jdbc.update("update receipt_pin_attempts set failures=0,locked_until=null where tenant_id=? and approver_id=?",tenant,request.approverId());
        UUID id=UUID.randomUUID();
        jdbc.update("insert into receipt_approvals(request_id,tenant_id,branch_id,action_type,target_id,fingerprint,requested_by,approved_by,reason) values (?,?,?,?,?,?,?,?,?)",id,tenant,branch,request.actionType(),request.targetId(),request.fingerprint(),requester,request.approverId(),request.reason());
        return new Result(200,"Approved",get(requester,id));
    }
    public Result enroll(UUID userId,PinEnrollment input){
        scope();UUID tenant=TenantContextHolder.requireTenantId();
        jdbc.update("insert into receipt_pin_attempts(tenant_id,approver_id) values (?,?) on conflict do nothing",tenant,userId);
        var lock=jdbc.query("select locked_until from receipt_pin_attempts where tenant_id=? and approver_id=? for update",(r,n)->r.getTimestamp(1)==null?Instant.EPOCH:r.getTimestamp(1).toInstant(),tenant,userId).getFirst();
        if(lock.isAfter(Instant.now()))return new Result(429,"Approval credential is temporarily locked",null);
        var user=users.findById(userId);
        boolean valid=user.isPresent()&&tenant.equals(user.get().getTenantId())&&user.get().getStatus()==UserStatus.ACTIVE&&java.util.Set.of("OWNER","MANAGER").contains(user.get().getRoleCode())&&user.get().getPasswordHash()!=null&&encoder.matches(input.currentCredential(),user.get().getPasswordHash());
        if(!valid){jdbc.update("update receipt_pin_attempts set failures=case when locked_until is not null and locked_until<=CURRENT_TIMESTAMP then 1 else failures+1 end,locked_until=case when (case when locked_until is not null and locked_until<=CURRENT_TIMESTAMP then 1 else failures+1 end)>=3 then CURRENT_TIMESTAMP+interval '5 minutes' else null end where tenant_id=? and approver_id=?",tenant,userId);return new Result(403,"Invalid current credential or permissions",null);}
        jdbc.update("insert into receipt_approver_pins(tenant_id,user_id,pin_hash) values (?,?,?) on conflict(tenant_id,user_id) do update set pin_hash=excluded.pin_hash,updated_at=CURRENT_TIMESTAMP",tenant,userId,encoder.encode(input.newPin()));
        jdbc.update("update receipt_pin_attempts set failures=0,locked_until=null where tenant_id=? and approver_id=?",tenant,userId);
        return new Result(200,"Approval PIN configured",null);
    }
    public Approval get(UUID requester,UUID id){
        scope();var rows=jdbc.query("select a.* from receipt_approvals a where request_id=? and tenant_id=? and branch_id=? and requested_by=? and status='APPROVED' and expires_at>CURRENT_TIMESTAMP and not exists(select 1 from receipt_approver_pins p where p.tenant_id=a.tenant_id and p.user_id=a.approved_by and p.updated_at>a.created_at)",
            (r,n)->new Approval(id,r.getObject("tenant_id",UUID.class),r.getObject("branch_id",UUID.class),r.getString("action_type"),r.getObject("target_id",UUID.class),r.getString("fingerprint"),r.getObject("requested_by",UUID.class),r.getObject("approved_by",UUID.class),r.getTimestamp("expires_at").toInstant()),id,TenantContextHolder.requireTenantId(),TenantContextHolder.requireBranchId(),requester);
        if(rows.isEmpty())throw new BadRequestException("Approval missing, expired or outside scope");var approval=rows.getFirst();var approver=users.findById(approval.approvedBy());if(approver.isEmpty()||!approval.tenantId().equals(approver.get().getTenantId())||approver.get().getStatus()!=UserStatus.ACTIVE||!java.util.Set.of("OWNER","MANAGER").contains(approver.get().getRoleCode()))throw new BadRequestException("Approver no longer has permission");return approval;
    }
}
