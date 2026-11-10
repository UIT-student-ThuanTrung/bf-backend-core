package com.bf.auth;

import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.ReceiptApprovalService;
import com.bf.common.multitenancy.TenantContextHolder;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="INVENTORY_TEST_JDBC_URL",matches=".*[/]inventory_us40_test([?].*)?")
class ReceiptApprovalPostgresTest {
    static HikariDataSource admin,runtime;static JdbcTemplate jdbc,adminJdbc;static TransactionTemplate tx;static String schema,role;
    UserRepository users;ReceiptApprovalService service;UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),requester=UUID.randomUUID(),manager=UUID.randomUUID();
    @BeforeAll static void start()throws Exception{
        var a=new HikariConfig();a.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));a.setUsername(System.getenv("INVENTORY_TEST_DB_USER"));a.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));admin=new HikariDataSource(a);adminJdbc=new JdbcTemplate(admin);
        String suffix=UUID.randomUUID().toString().replace("-","");schema="approval_test_"+suffix;role="approval_role_"+suffix;adminJdbc.execute("CREATE SCHEMA "+schema);
        try(var connection=admin.getConnection();var statement=connection.createStatement()){
            statement.execute("SET search_path TO "+schema);
            statement.execute(new ClassPathResource("db/migration/V9__receipt_approvals.sql").getContentAsString(StandardCharsets.UTF_8));
            statement.execute(new ClassPathResource("db/migration/V10__receipt_approver_pins.sql").getContentAsString(StandardCharsets.UTF_8));
        }
        adminJdbc.execute("CREATE ROLE "+role+" NOLOGIN NOSUPERUSER NOBYPASSRLS");adminJdbc.execute("GRANT "+role+" TO "+System.getenv("INVENTORY_TEST_DB_USER"));adminJdbc.execute("GRANT USAGE ON SCHEMA "+schema+" TO "+role);adminJdbc.execute("GRANT SELECT,INSERT,UPDATE ON ALL TABLES IN SCHEMA "+schema+" TO "+role);
        var r=new HikariConfig();r.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));r.setUsername(System.getenv("INVENTORY_TEST_DB_USER"));r.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));r.setSchema(schema);r.setConnectionInitSql("SET ROLE "+role);runtime=new HikariDataSource(r);jdbc=new JdbcTemplate(runtime);tx=new TransactionTemplate(new DataSourceTransactionManager(runtime));
    }
    @AfterAll static void stop(){if(runtime!=null)runtime.close();if(admin!=null){adminJdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");adminJdbc.execute("DROP ROLE IF EXISTS "+role);admin.close();}}
    @BeforeEach void setup(){
        TenantContextHolder.setTenantId(tenant);TenantContextHolder.setBranchId(branch);users=mock(UserRepository.class);var encoder=new BCryptPasswordEncoder();
        var user=User.builder().id(manager).tenantId(tenant).roleCode("MANAGER").status(UserStatus.ACTIVE).passwordHash(encoder.encode("1234")).build();when(users.findById(manager)).thenReturn(Optional.of(user));service=new ReceiptApprovalService(users,encoder,jdbc);
    }
    @AfterEach void clear(){TenantContextHolder.clear();}
    ReceiptApprovalService.Request input(String pin){return new ReceiptApprovalService.Request(manager,pin,UUID.randomUUID(),"RECEIPT_PRICE_VARIANCE","a".repeat(64),"Approve receipt price");}
    @Test void pinsAreRateLimitedAndFailedAttemptsAreCommitted(){
        for(int i=0;i<3;i++)assertThat(tx.execute(s->service.approve(requester,input("0000"))).status()).isEqualTo(403);
        assertThat(tx.execute(s->service.approve(requester,input("1234"))).status()).isEqualTo(429);
    }
    @Test void validManagerApprovalIsBoundToRequesterTenantBranchTargetAndFingerprint(){
        var input=input("1234");var result=tx.execute(s->service.approve(requester,input));assertThat(result.status()).isEqualTo(200);var approval=result.approval();
        assertThat(approval.targetId()).isEqualTo(input.targetId());assertThat(approval.fingerprint()).isEqualTo(input.fingerprint());assertThat(approval.approvedBy()).isEqualTo(manager);
        assertThatThrownBy(()->tx.execute(s->service.get(UUID.randomUUID(),approval.requestId()))).hasMessageContaining("outside scope");
        TenantContextHolder.setBranchId(UUID.randomUUID());assertThatThrownBy(()->tx.execute(s->service.get(requester,approval.requestId()))).hasMessageContaining("outside scope");
        assertThat(input.toString()).doesNotContain("1234");
    }
    @Test void wrongTenantOrRoleCannotApprove(){
        var user=User.builder().id(manager).tenantId(UUID.randomUUID()).roleCode("MANAGER").status(UserStatus.ACTIVE).passwordHash(new BCryptPasswordEncoder().encode("1234")).build();when(users.findById(manager)).thenReturn(Optional.of(user));
        assertThat(tx.execute(s->service.approve(requester,input("1234"))).status()).isEqualTo(403);
    }
    @Test void ownerCanEnrollSeparateApprovalPinWithoutChangingLoginPassword(){
        var encoder=new BCryptPasswordEncoder();var owner=User.builder().id(manager).tenantId(tenant).roleCode("OWNER").status(UserStatus.ACTIVE).passwordHash(encoder.encode("owner-password-test")).build();when(users.findById(manager)).thenReturn(Optional.of(owner));
        var enrollment=new ReceiptApprovalService.PinEnrollment("owner-password-test","9876");assertThat(tx.execute(s->service.enroll(manager,enrollment)).status()).isEqualTo(200);
        var request=new ReceiptApprovalService.Request(manager,"9876",UUID.randomUUID(),"RECEIPT_ADJUST","a".repeat(64),"Receipt correction");assertThat(tx.execute(s->service.approve(requester,request)).status()).isEqualTo(200);
        assertThat(enrollment.toString()).doesNotContain("9876","owner-password-test");assertThat(encoder.matches("owner-password-test",owner.getPasswordHash())).isTrue();
    }
    @Test void disabledApproverInvalidatesPreviouslyIssuedApproval(){
        var result=tx.execute(s->service.approve(requester,input("1234")));var disabled=User.builder().id(manager).tenantId(tenant).roleCode("CASHIER").status(UserStatus.ACTIVE).passwordHash("unused").build();when(users.findById(manager)).thenReturn(Optional.of(disabled));
        assertThatThrownBy(()->tx.execute(s->service.get(requester,result.approval().requestId()))).hasMessageContaining("no longer");
    }
}
