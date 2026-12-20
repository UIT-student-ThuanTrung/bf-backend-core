package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.auth.controller.ReceiptApprovalController;
import com.bf.auth.device.PosDeviceApi;
import com.bf.auth.device.PosDeviceStore;
import com.bf.auth.dto.response.ReceiptApproverPage.ReceiptApprover;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.GlobalExceptionHandler;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.exception.ReceiptApprovalUnavailableException;
import com.bf.auth.repository.ReceiptApproverRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.ReceiptApprovalService;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.auth.service.ShiftApprovalPinService.Decision;
import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@EnabledIfEnvironmentVariable(
        named = "INVENTORY_TEST_JDBC_URL",
        matches = ".*[/]inventory_us40_test([?].*)?")
class ReceiptApprovalPostgresTest {
    private static HikariDataSource admin;
    private static HikariDataSource runtime;
    private static JdbcTemplate jdbc;
    private static JdbcTemplate adminJdbc;
    private static TransactionTemplate tx;
    private static String schema;
    private static String role;

    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID requester = UUID.randomUUID();
    private final UUID manager = UUID.randomUUID();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private UserRepository users;
    private ReceiptApprovalService service;

    @BeforeAll
    static void start() {
        var bootstrapConfig = new HikariConfig();
        bootstrapConfig.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));
        bootstrapConfig.setUsername(System.getenv("INVENTORY_TEST_DB_USER"));
        bootstrapConfig.setPassword(System.getenv("INVENTORY_TEST_DB_PASSWORD"));
        admin = new HikariDataSource(bootstrapConfig);
        adminJdbc = new JdbcTemplate(admin);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        schema = "approval_test_" + suffix;
        role = "approval_role_" + suffix;
        Flyway.configure()
                .dataSource(admin)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        String runtimePassword = UUID.randomUUID().toString();
        adminJdbc.execute(
                "CREATE ROLE "
                        + role
                        + " LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD '"
                        + runtimePassword
                        + "'");
        adminJdbc.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        adminJdbc.execute(
                "GRANT SELECT,INSERT,UPDATE ON ALL TABLES IN SCHEMA " + schema + " TO " + role);
        var runtimeConfig = new HikariConfig();
        runtimeConfig.setJdbcUrl(System.getenv("INVENTORY_TEST_JDBC_URL"));
        runtimeConfig.setUsername(role);
        runtimeConfig.setPassword(runtimePassword);
        runtimeConfig.setSchema(schema);
        runtimeConfig.setMaximumPoolSize(8);
        runtime = new HikariDataSource(runtimeConfig);
        jdbc = new JdbcTemplate(runtime);
        tx = new TransactionTemplate(new DataSourceTransactionManager(runtime));
        assertThat(jdbc.queryForObject("select current_user=session_user", Boolean.class)).isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "select rolsuper or rolbypassrls from pg_roles where"
                                        + " rolname=current_user",
                                Boolean.class))
                .isFalse();
    }

    @AfterAll
    static void stop() {
        if (runtime != null) {
            runtime.close();
        }
        if (admin != null) {
            if (schema != null) {
                adminJdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
            if (role != null) {
                adminJdbc.execute("DROP ROLE IF EXISTS " + role);
            }
            admin.close();
        }
    }

    @BeforeEach
    void setup() {
        setScope();
        users = mock(UserRepository.class);
        when(users.findById(manager)).thenReturn(Optional.of(manager("MANAGER", tenant, "1234")));
        service =
                new ReceiptApprovalService(
                        users, encoder, jdbc, new ReceiptApproverRepository(jdbc));
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    private void setScope() {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
    }

    private User manager(String roleCode, UUID tenantId, String password) {
        return User.builder()
                .id(manager)
                .tenantId(tenantId)
                .roleCode(roleCode)
                .status(UserStatus.ACTIVE)
                .passwordHash(encoder.encode(password))
                .build();
    }

    private ReceiptApprovalService.Request input(String pin) {
        return new ReceiptApprovalService.Request(
                manager,
                pin,
                UUID.randomUUID(),
                "RECEIPT_PRICE_VARIANCE",
                "a".repeat(64),
                "Approve receipt price");
    }

    private ReceiptApprovalService.Result enroll(String pin) {
        return tx.execute(
                transaction ->
                        service.enroll(
                                manager, new ReceiptApprovalService.PinEnrollment("1234", pin)));
    }

    @Test
    void pinsAreRateLimitedAndFailedAttemptsAreCommitted() {
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThat(
                            tx.execute(transaction -> service.approve(requester, input("0000")))
                                    .status())
                    .isEqualTo(403);
        }
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(429);
        assertThat(failures()).isEqualTo(3);
    }

    @Test
    void validManagerApprovalIsBoundToRequesterTenantBranchTargetAndFingerprint() {
        var request = input("1234");
        var result = tx.execute(transaction -> service.approve(requester, request));
        assertThat(result.status()).isEqualTo(200);
        var approval = result.approval();
        assertThat(approval.targetId()).isEqualTo(request.targetId());
        assertThat(approval.fingerprint()).isEqualTo(request.fingerprint());
        assertThat(approval.approvedBy()).isEqualTo(manager);
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        transaction ->
                                                service.get(
                                                        UUID.randomUUID(), approval.requestId())))
                .hasMessageContaining("outside scope");
        TenantContextHolder.setBranchId(UUID.randomUUID());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        transaction ->
                                                service.get(requester, approval.requestId())))
                .hasMessageContaining("outside scope");
        setScope();
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        transaction ->
                                                service.get(requester, approval.requestId())))
                .hasMessageContaining("outside scope");
        assertThat(request.toString()).doesNotContain("1234");
    }

    @Test
    void wrongTenantOrRoleCannotApprove() {
        when(users.findById(manager))
                .thenReturn(Optional.of(manager("MANAGER", UUID.randomUUID(), "1234")));
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(403);
        when(users.findById(manager)).thenReturn(Optional.of(manager("CASHIER", tenant, "1234")));
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(403);
    }

    @Test
    void ownerCanEnrollSeparateApprovalPinWithoutChangingLoginPassword() {
        var owner = manager("OWNER", tenant, "owner-password-test");
        when(users.findById(manager)).thenReturn(Optional.of(owner));
        var enrollment = new ReceiptApprovalService.PinEnrollment("owner-password-test", "9876");
        assertThat(tx.execute(transaction -> service.enroll(manager, enrollment)).status())
                .isEqualTo(200);
        var request =
                new ReceiptApprovalService.Request(
                        manager,
                        "9876",
                        UUID.randomUUID(),
                        "RECEIPT_ADJUST",
                        "a".repeat(64),
                        "Receipt correction");
        assertThat(tx.execute(transaction -> service.approve(requester, request)).status())
                .isEqualTo(200);
        assertThat(enrollment.toString()).doesNotContain("9876", "owner-password-test");
        assertThat(encoder.matches("owner-password-test", owner.getPasswordHash())).isTrue();
    }

    @Test
    void disabledApproverInvalidatesPreviouslyIssuedApproval() {
        var result = tx.execute(transaction -> service.approve(requester, input("1234")));
        when(users.findById(manager)).thenReturn(Optional.of(manager("CASHIER", tenant, "unused")));
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        transaction ->
                                                service.get(
                                                        requester, result.approval().requestId())))
                .hasMessageContaining("no longer");
    }

    @Test
    void olderEnrollmentTransactionMustRevokeGrantCommittedBeforePinWrite() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var enrollment =
                    worker.submit(
                            () -> {
                                TenantContextHolder.setTenantId(tenant);
                                TenantContextHolder.setBranchId(branch);
                                try {
                                    return tx.execute(
                                            transaction -> {
                                                jdbc.queryForObject(
                                                        "select CURRENT_TIMESTAMP",
                                                        Timestamp.class);
                                                started.countDown();
                                                await(resume);
                                                return service.enroll(
                                                        manager,
                                                        new ReceiptApprovalService.PinEnrollment(
                                                                "1234", "9876"));
                                            });
                                } finally {
                                    TenantContextHolder.clear();
                                }
                            });
            try {
                await(started);
                var grant =
                        tx.execute(transaction -> service.approve(requester, input("1234")))
                                .approval();
                resume.countDown();
                assertThat(enrollment.get(20, TimeUnit.SECONDS).status()).isEqualTo(200);
                assertThatThrownBy(
                                () ->
                                        tx.execute(
                                                transaction ->
                                                        service.get(requester, grant.requestId())))
                        .hasMessageContaining("expired or outside scope");
            } finally {
                resume.countDown();
            }
        }
    }

    @Test
    void olderApprovalTransactionMustIssueWithPinCommittedBeforeItsLock() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var approval =
                    worker.submit(
                            () -> {
                                TenantContextHolder.setTenantId(tenant);
                                TenantContextHolder.setBranchId(branch);
                                try {
                                    return tx.execute(
                                            transaction -> {
                                                jdbc.queryForObject(
                                                        "select CURRENT_TIMESTAMP",
                                                        Timestamp.class);
                                                started.countDown();
                                                await(resume);
                                                return service.approve(requester, input("9876"));
                                            });
                                } finally {
                                    TenantContextHolder.clear();
                                }
                            });
            try {
                await(started);
                assertThat(
                                tx.execute(
                                                transaction ->
                                                        service.enroll(
                                                                manager,
                                                                new ReceiptApprovalService
                                                                        .PinEnrollment(
                                                                        "1234", "9876")))
                                        .status())
                        .isEqualTo(200);
                resume.countDown();
                assertThat(approval.get(20, TimeUnit.SECONDS).status()).isEqualTo(200);
            } finally {
                resume.countDown();
            }
        }
    }

    @Test
    void sequentialPinReplacementRevokesOldGrantAndAcceptsNewPin() {
        assertThat(enroll("1234").status()).isEqualTo(200);
        var old = tx.execute(transaction -> service.approve(requester, input("1234"))).approval();
        assertThat(enroll("9876").status()).isEqualTo(200);
        assertThatThrownBy(() -> tx.execute(transaction -> service.get(requester, old.requestId())))
                .hasMessageContaining("outside scope");
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(403);
        assertThat(tx.execute(transaction -> service.approve(requester, input("9876"))).status())
                .isEqualTo(200);
    }

    @Test
    void grantExpiresAtReadTimeEvenWhenTransactionStartedBeforeExpiry() {
        var grant = tx.execute(transaction -> service.approve(requester, input("1234"))).approval();
        assertThatThrownBy(
                        () ->
                                tx.execute(
                                        transaction -> {
                                            jdbc.queryForObject(
                                                    "select CURRENT_TIMESTAMP", Timestamp.class);
                                            adminJdbc.update(
                                                    "update "
                                                            + schema
                                                            + ".receipt_approvals set"
                                                            + " expires_at=clock_timestamp()-interval"
                                                            + " '1 microsecond' where request_id=?",
                                                    grant.requestId());
                                            return service.get(requester, grant.requestId());
                                        }))
                .hasMessageContaining("outside scope");
    }

    @Test
    void grantKeepsFiveMinuteLifetimeFromIssueTime() {
        var grant = tx.execute(transaction -> service.approve(requester, input("1234"))).approval();
        Instant issued =
                adminJdbc
                        .queryForObject(
                                "select created_at from "
                                        + schema
                                        + ".receipt_approvals where request_id=?",
                                Timestamp.class,
                                grant.requestId())
                        .toInstant();
        assertThat(Duration.between(issued, grant.expiresAt())).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void expiredLockoutRestartsCounterInAnOlderTransaction() {
        assertThat(tx.execute(transaction -> service.approve(requester, input("0000"))).status())
                .isEqualTo(403);
        tx.executeWithoutResult(
                transaction -> {
                    jdbc.queryForObject("select CURRENT_TIMESTAMP", Timestamp.class);
                    adminJdbc.update(
                            "update "
                                    + schema
                                    + ".receipt_pin_attempts set"
                                    + " failures=3,locked_until=clock_timestamp()-interval '1"
                                    + " microsecond' where tenant_id=? and approver_id=?",
                            tenant,
                            manager);
                    assertThat(service.approve(requester, input("0000")).status()).isEqualTo(403);
                });
        assertThat(failures()).isEqualTo(1);
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(200);
    }

    @Test
    void concurrentFailedAttemptsCommitThreeCountersAndLockFourth() throws Exception {
        var ready = new CyclicBarrier(4);
        var results = new ArrayList<Integer>();
        try (var workers = Executors.newFixedThreadPool(4)) {
            var attempts = new ArrayList<Future<Integer>>();
            for (int index = 0; index < 4; index++) {
                attempts.add(
                        workers.submit(
                                () -> {
                                    setScope();
                                    try {
                                        ready.await(10, TimeUnit.SECONDS);
                                        return tx.execute(
                                                        transaction ->
                                                                service.approve(
                                                                        requester, input("0000")))
                                                .status();
                                    } finally {
                                        TenantContextHolder.clear();
                                    }
                                }));
            }
            for (var attempt : attempts) {
                results.add(attempt.get(20, TimeUnit.SECONDS));
            }
        }
        assertThat(results).containsExactlyInAnyOrder(403, 403, 403, 429);
        assertThat(failures()).isEqualTo(3);
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(429);
    }

    @Test
    void pinChangeRollbackPreservesOldPinAndGrant() {
        assertThat(enroll("1234").status()).isEqualTo(200);
        var grant = tx.execute(transaction -> service.approve(requester, input("1234"))).approval();
        assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        transaction -> {
                                            service.enroll(
                                                    manager,
                                                    new ReceiptApprovalService.PinEnrollment(
                                                            "1234", "9876"));
                                            throw new IllegalStateException("rollback probe");
                                        }))
                .hasMessage("rollback probe");
        var restored = tx.execute(transaction -> service.get(requester, grant.requestId()));
        assertThat(restored).isEqualTo(grant);
        assertThat(tx.execute(transaction -> service.approve(requester, input("1234"))).status())
                .isEqualTo(200);
    }

    @Test
    void approvalRollbackLeavesNoGrantOrAttemptRow() {
        assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        transaction -> {
                                            service.approve(requester, input("1234"));
                                            throw new IllegalStateException("rollback probe");
                                        }))
                .hasMessage("rollback probe");
        assertThat(
                        adminJdbc.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".receipt_approvals where tenant_id=?",
                                Integer.class,
                                tenant))
                .isZero();
        assertThat(
                        adminJdbc.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".receipt_pin_attempts where tenant_id=?",
                                Integer.class,
                                tenant))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "select nullif(current_setting('app.tenant_id',true),'')",
                                String.class))
                .isNull();
    }

    @Test
    void httpUsesRealJpaUserAndCommitsBeforeReturningApproval() throws Exception {
        adminJdbc.update(
                "insert into " + schema + ".tenants(id,tenant_code,tenant_name) values (?,?,?)",
                tenant,
                "qa-" + tenant,
                "Owned receipt fixture");
        adminJdbc.update(
                """
                insert into %s.users(id,tenant_id,username,password_hash,full_name,role_code,status)
                values (?,?,?,?,?,'MANAGER','ACTIVE')
                """
                        .formatted(schema),
                manager,
                tenant,
                "manager-" + manager,
                encoder.encode("1234"),
                "QA manager");
        var entityManagers = new LocalContainerEntityManagerFactoryBean();
        entityManagers.setDataSource(runtime);
        entityManagers.setPackagesToScan("com.bf.auth.entity");
        entityManagers.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        entityManagers.setJpaPropertyMap(
                Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.show_sql", "false"));
        entityManagers.afterPropertiesSet();
        try {
            var entityManagerFactory = entityManagers.getObject();
            var actualUsers =
                    new JpaRepositoryFactory(
                                    SharedEntityManagerCreator.createSharedEntityManager(
                                            entityManagerFactory))
                            .getRepository(UserRepository.class);
            var transactionManager = new JpaTransactionManager(entityManagerFactory);
            var proxy =
                    new ProxyFactory(
                            new ReceiptApprovalService(
                                    actualUsers,
                                    encoder,
                                    jdbc,
                                    new ReceiptApproverRepository(jdbc)));
            proxy.setProxyTargetClass(true);
            proxy.addAdvice(
                    new TransactionInterceptor(
                            transactionManager, new AnnotationTransactionAttributeSource()));
            var proxiedService = (ReceiptApprovalService) proxy.getProxy();
            var mvc =
                    MockMvcBuilders.standaloneSetup(new ReceiptApprovalController(proxiedService))
                            .setControllerAdvice(new GlobalExceptionHandler())
                            .build();
            var principal = new UsernamePasswordAuthenticationToken(requester.toString(), "unused");
            String request =
                    """
                    {"approverId":"%s","pin":"1234","targetId":"%s","actionType":"RECEIPT_PRICE_VARIANCE",
                     "fingerprint":"%s","reason":"Owned HTTP receipt approval"}
                    """
                            .formatted(manager, UUID.randomUUID(), "a".repeat(64));
            mvc.perform(
                            post("/api/v1/auth/receipt-approvals")
                                    .principal(principal)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(request))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.approvedBy").value(manager.toString()));
            assertThat(
                            adminJdbc.queryForObject(
                                    "select count(*) from "
                                            + schema
                                            + ".receipt_approvals where tenant_id=?",
                                    Integer.class,
                                    tenant))
                    .isEqualTo(1);

            var managerPrincipal =
                    new UsernamePasswordAuthenticationToken(manager.toString(), "unused");
            var other = UUID.randomUUID();
            lookupTenant(other);
            TenantContextHolder.setTenantId(other);
            try {
                mvc.perform(post("/api/v1/auth/receipt-approvals").principal(principal)
                                .contentType(MediaType.APPLICATION_JSON).content(request))
                        .andExpect(status().isForbidden());
                mvc.perform(put("/api/v1/auth/receipt-approvals/pin").principal(managerPrincipal)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"currentCredential\":\"1234\",\"newPin\":\"9876\"}"))
                        .andExpect(status().isForbidden());
                mvc.perform(get("/api/v1/auth/receipt-approvals/approvers").principal(principal))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.content.length()").value(0));
            } finally {
                setScope();
            }
            mvc.perform(
                            put("/api/v1/auth/receipt-approvals/pin")
                                    .principal(managerPrincipal)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"currentCredential\":\"1234\",\"newPin\":\"9876\"}"))
                    .andExpect(status().isOk());
            UUID grantId =
                    adminJdbc.queryForObject(
                            "select request_id from "
                                    + schema
                                    + ".receipt_approvals where tenant_id=?",
                            UUID.class,
                            tenant);
            assertThatThrownBy(() -> proxiedService.get(requester, grantId))
                    .hasMessageContaining("outside scope");
            assertThat(proxiedService.approve(requester, input("9876")).status()).isEqualTo(200);

            var transactions = new TransactionTemplate(transactionManager);
            assertThatThrownBy(
                            () ->
                                    transactions.executeWithoutResult(
                                            transaction -> {
                                                proxiedService.enroll(
                                                        manager,
                                                        new ReceiptApprovalService.PinEnrollment(
                                                                "1234", "5555"));
                                                throw new IllegalStateException(
                                                        "JPA transaction rollback probe");
                                            }))
                    .hasMessage("JPA transaction rollback probe");
            assertThat(proxiedService.approve(requester, input("9876")).status()).isEqualTo(200);
        } finally {
            entityManagers.destroy();
        }
    }

    private int failures() {
        return adminJdbc.queryForObject(
                "select failures from "
                        + schema
                        + ".receipt_pin_attempts where tenant_id=? and approver_id=?",
                Integer.class,
                tenant,
                manager);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    private void shiftActor(String roleCode) {
        lookupTenant(tenant);
        lookupUser(manager, tenant, "Reviewer", roleCode, "ACTIVE");
        adminJdbc.update(
                "insert into "
                        + schema
                        + ".branches(id,tenant_id,branch_code,name) values (?,?,'A','Review')",
                branch,
                tenant);
    }

    @Test
    void standaloneApprovalScopeValidatesActorWithTransactionLocalIsolation() {
        shiftActor("MANAGER");
        adminJdbc.update("update " + schema + ".users set branch_id=? where id=?", branch, manager);
        var proxy = new ProxyFactory(new PosDeviceStore(jdbc));
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(
                new TransactionInterceptor(
                        new DataSourceTransactionManager(runtime),
                        new AnnotationTransactionAttributeSource()));
        var store = (PosDeviceStore) proxy.getProxy();
        var valid = new PosDeviceApi.Scope(
                manager, tenant, branch, "MANAGER", "a".repeat(64), Instant.now().plusSeconds(60), "");
        store.prepare(valid);
        assertThat(jdbc.queryForObject(
                "select count(*) from branches where id=?", Integer.class, branch)).isZero();
        var foreign = new PosDeviceApi.Scope(
                manager, UUID.randomUUID(), branch, "MANAGER", valid.key(), valid.expiry(), "");
        assertThatThrownBy(() -> store.prepare(foreign))
                .isInstanceOfSatisfying(IdentityOperationException.class,
                        error -> assertThat(error.reason()).isEqualTo("POS_DEVICE_SCOPE_FORBIDDEN"));
    }

    private Decision verifyItem(UUID caller, String pin) {
        var pins = new ShiftApprovalPinService(service, jdbc, encoder);
        return tx.execute(t -> pins.verifyItemChange(manager, caller, pin));
    }

    @Test
    void itemChangeNeedsIndependentRegisteredBranchPinAndLocksAfterThreeFailures() {
        shiftActor("MANAGER");
        String assignment = "update " + schema + ".users set branch_id=? where id=?";
        adminJdbc.update(assignment, branch, manager);
        assertThat(verifyItem(requester, "1234")).isEqualTo(Decision.DENIED);
        assertThat(enroll("9865").status()).isEqualTo(200);
        assertThat(verifyItem(manager, "9865")).isEqualTo(Decision.DENIED);
        assertThat(verifyItem(requester, "9865")).isEqualTo(Decision.ITEM_CHANGE_VERIFIED);
        adminJdbc.update(assignment, null, manager);
        assertThat(verifyItem(requester, "9865")).isEqualTo(Decision.DENIED);
        adminJdbc.update(assignment, branch, manager);
        for (int i = 0; i < 3; i++) {
            assertThat(verifyItem(requester, "1111")).isEqualTo(Decision.DENIED);
        }
        assertThat(verifyItem(requester, "9865")).isEqualTo(Decision.LOCKED);
    }

    @Test
    void discountPinRequiresAnIndependentReviewerInTheCorrectRoleAndBranch() {
        shiftActor("MANAGER");
        String assignment = "update " + schema + ".users set branch_id=? where id=?";
        adminJdbc.update(assignment, branch, manager);
        assertThat(enroll("9865").status()).isEqualTo(200);
        var pins = new ShiftApprovalPinService(service, jdbc, encoder);
        Decision cashier = tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "9865"));
        Decision managerRequest = tx.execute(t -> pins.verifyDiscount(manager, requester, "MANAGER", "9865"));
        Decision sameActor = tx.execute(t -> pins.verifyDiscount(manager, manager, "CASHIER", "9865"));
        assertThat(cashier).isEqualTo(Decision.DISCOUNT_VERIFIED);
        assertThat(managerRequest).isEqualTo(Decision.DENIED);
        assertThat(sameActor).isEqualTo(Decision.DENIED);
        var forCashier = tx.execute(t -> pins.discountApprovers(requester, "CASHIER"));
        var forManager = tx.execute(t -> pins.discountApprovers(requester, "MANAGER"));
        var self = tx.execute(t -> pins.discountApprovers(manager, "CASHIER"));
        assertThat(forCashier).extracting(ShiftApprovalPinService.DiscountApprover::approverId)
                .containsExactly(manager);
        assertThat(forManager).isEmpty();
        assertThat(self).isEmpty();
        adminJdbc.update(assignment, null, manager);
        Decision revokedBranch = tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "9865"));
        assertThat(revokedBranch).isEqualTo(Decision.DENIED);
    }

    private Decision verifyShift(UUID closer, String pin) {
        var pins = new ShiftApprovalPinService(service, jdbc, encoder);
        return tx.execute(t -> pins.verifyVariance(manager, closer, pin));
    }

    @Test
    void shiftPinNeedsRegistrationSameBranchAndIndependentReviewer() {
        shiftActor("MANAGER");
        String assignment = "update " + schema + ".users set branch_id=? where id=?";
        adminJdbc.update(assignment, branch, manager);
        assertThat(verifyShift(requester, "1234")).isEqualTo(Decision.DENIED);
        assertThat(enroll("9865").status()).isEqualTo(200);
        assertThat(verifyShift(manager, "9865")).isEqualTo(Decision.DENIED);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.VARIANCE_VERIFIED);
        adminJdbc.update(assignment, null, manager);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.DENIED);
        adminJdbc.update(assignment, branch, manager);
        UUID other = UUID.randomUUID();
        adminJdbc.update(
                "insert into "
                        + schema
                        + ".branches(id,tenant_id,branch_code,name) values (?,?,'B','Other')",
                other,
                tenant);
        TenantContextHolder.setBranchId(other);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.DENIED);
        assertThat(tx.execute(t -> service.approve(requester, input("9865"))).status())
                .isEqualTo(200);
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.DENIED);
    }

    @Test
    void shiftForceCloseNeedsOwnPinAndReasonAndCannotApproveVariance() {
        shiftActor("MANAGER");
        adminJdbc.update("update " + schema + ".users set branch_id=? where id=?", branch, manager);
        var pins = new ShiftApprovalPinService(service, jdbc, encoder);
        String reason = "Cashier forgot to close";
        assertThat(enroll("9865").status()).isEqualTo(200);
        Decision blank = tx.execute(t -> pins.verifyForceClose(manager, "9865", "  "));
        Decision other = tx.execute(t -> pins.verifyForceClose(requester, "9865", reason));
        Decision password = tx.execute(t -> pins.verifyForceClose(manager, "1234", reason));
        Decision own = tx.execute(t -> pins.verifyForceClose(manager, "9865", reason));
        assertThat(blank).isEqualTo(Decision.DENIED);
        assertThat(other).isEqualTo(Decision.DENIED);
        assertThat(password).isEqualTo(Decision.DENIED);
        assertThat(own).isEqualTo(Decision.FORCE_CLOSE_VERIFIED);
        assertThat(verifyShift(manager, "9865")).isEqualTo(Decision.DENIED);
    }

    @Test
    void shiftOwnerRequiresOwnershipAndActiveBranch() {
        shiftActor("OWNER");
        when(users.findById(manager)).thenReturn(Optional.of(manager("OWNER", tenant, "1234")));
        assertThat(enroll("9865").status()).isEqualTo(200);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.DENIED);
        adminJdbc.update(
                "update " + schema + ".tenants set owner_id=? where id=?", manager, tenant);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.VARIANCE_VERIFIED);
        adminJdbc.update("update " + schema + ".branches set status='INACTIVE' where id=?", branch);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.DENIED);
    }

    @Test
    void discountPinReportsLockOnThirdFailureAndAcceptsCorrectPinAfterExpiry() {
        shiftActor("MANAGER");
        adminJdbc.update("update " + schema + ".users set branch_id=? where id=?", branch, manager);
        assertThat(enroll("9865").status()).isEqualTo(200);
        var pins = new ShiftApprovalPinService(service, jdbc, encoder);
        for (int attempt = 0; attempt < 2; attempt++) {
            Decision denied =
                    tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "1234"));
            assertThat(denied).isEqualTo(Decision.DENIED);
        }
        Decision third = tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "1234"));
        assertThat(third).isEqualTo(Decision.LOCKED);
        Decision locked = tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "9865"));
        assertThat(locked).isEqualTo(Decision.LOCKED);

        adminJdbc.update(
                "update " + schema + ".receipt_pin_attempts"
                        + " set locked_until=clock_timestamp() where tenant_id=? and approver_id=?",
                tenant,
                manager);
        Decision expired = tx.execute(t -> pins.verifyDiscount(manager, requester, "CASHIER", "9865"));
        assertThat(expired).isEqualTo(Decision.DISCOUNT_VERIFIED);
    }

    @Test
    void shiftPinLocksAfterThreeCommittedFailuresAndExpires() {
        shiftActor("MANAGER");
        adminJdbc.update("update " + schema + ".users set branch_id=? where id=?", branch, manager);
        assertThat(enroll("9865").status()).isEqualTo(200);
        for (int i = 0; i < 3; i++) {
            assertThat(verifyShift(requester, "1234")).isEqualTo(Decision.DENIED);
        }
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.LOCKED);
        String table = schema + ".receipt_pin_attempts";
        assertThat(
                        adminJdbc.queryForObject(
                                "select locked_until between clock_timestamp()+interval '4 minutes'"
                                    + " and clock_timestamp()+interval '5 minutes' from "
                                        + table
                                        + " where tenant_id=? and approver_id=?",
                                Boolean.class,
                                tenant,
                                manager))
                .isTrue();
        adminJdbc.update(
                "update "
                        + table
                        + " set locked_until=clock_timestamp() where tenant_id=? and approver_id=?",
                tenant,
                manager);
        assertThat(verifyShift(requester, "9865")).isEqualTo(Decision.VARIANCE_VERIFIED);
    }

    private void lookupTenant(UUID id) {
        adminJdbc.update(
                "insert into " + schema + ".tenants(id,tenant_code,tenant_name) values (?,?,?)",
                id,
                "qa-" + id,
                "Owned lookup fixture");
    }

    private void lookupUser(UUID id, UUID tenantId, String name, String roleCode, String status) {
        adminJdbc.update(
                "insert into "
                        + schema
                        + ".users(id,tenant_id,username,password_hash,full_name,role_code,status)"
                        + " values (?,?,?,?,?,?,?)",
                id,
                tenantId,
                "lookup-" + id,
                encoder.encode("1234"),
                name,
                roleCode,
                status);
    }

    @Test
    void approverLookupRejectsForeignAndInactive() {
        lookupTenant(tenant);
        UUID foreign = UUID.randomUUID();
        lookupTenant(foreign);
        lookupUser(manager, tenant, "Allowed", "MANAGER", "ACTIVE");
        lookupUser(UUID.randomUUID(), foreign, "Foreign", "OWNER", "ACTIVE");
        lookupUser(UUID.randomUUID(), tenant, "Inactive", "OWNER", "INACTIVE");
        lookupUser(UUID.randomUUID(), tenant, "Locked", "MANAGER", "LOCKED");
        lookupUser(UUID.randomUUID(), tenant, "Not an approver", "STOREKEEPER", "ACTIVE");
        lookupUser(UUID.randomUUID(), tenant, "Platform role", "SUPER_ADMIN", "ACTIVE");
        var page = tx.execute(t -> service.approvers(0, 20));
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).extracting(ReceiptApprover::approverId).containsExactly(manager);
        TenantContextHolder.setTenantId(foreign);
        assertThat(tx.execute(t -> service.approvers(0, 20)).content())
                .noneMatch(a -> a.approverId().equals(manager));
    }

    @Test
    void approverLookupMatchesGrantAuthority() {
        lookupTenant(tenant);
        lookupUser(manager, tenant, "Manager", "MANAGER", "ACTIVE");
        var request = input("1234");
        assertThat(tx.execute(t -> service.approvers(0, 20)).content())
                .extracting(ReceiptApprover::roleCode)
                .containsExactly("MANAGER");
        assertThat(tx.execute(t -> service.approve(requester, request)).status()).isEqualTo(200);
        adminJdbc.update("update " + schema + ".users set status='INACTIVE' where id=?", manager);
        var inactive = manager("MANAGER", tenant, "1234");
        inactive.setStatus(UserStatus.INACTIVE);
        when(users.findById(manager)).thenReturn(Optional.of(inactive));
        assertThat(tx.execute(t -> service.approvers(0, 20)).content()).isEmpty();
        assertThat(tx.execute(t -> service.approve(requester, request)).status()).isEqualTo(403);
    }

    @Test
    void approverLookupPagedMinimalResponseHasNoSecretsOrSideEffects() throws Exception {
        lookupTenant(tenant);
        lookupUser(manager, tenant, "A manager", "MANAGER", "ACTIVE");
        UUID second = UUID.randomUUID();
        lookupUser(second, tenant, "B owner", "OWNER", "ACTIVE");
        var first = tx.execute(t -> service.approvers(0, 1));
        var next = tx.execute(t -> service.approvers(1, 1));
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.totalElements()).isEqualTo(2);
        assertThat(first.content().getFirst().approverId()).isEqualTo(manager);
        assertThat(next.content().getFirst().approverId()).isEqualTo(second);
        var mvc = MockMvcBuilders.standaloneSetup(new ReceiptApprovalController(service)).build();
        var result =
                tx.execute(
                        t -> {
                            try {
                                return mvc.perform(
                                                get("/api/v1/auth/receipt-approvals/approvers")
                                                        .param("size", "1"))
                                        .andExpect(status().isOk())
                                        .andExpect(
                                                jsonPath("$.data.content[0].approverId")
                                                        .value(manager.toString()))
                                        .andReturn();
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                        });
        var json = new ObjectMapper().readTree(result.getResponse().getContentAsString());
        assertThat(json.at("/data/content/0").size()).isEqualTo(3);
        assertThat(json.at("/data/content/0").has("displayName")).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("password", "pin", "email", "phone");
        assertThat(
                        adminJdbc.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".receipt_approvals where tenant_id=?",
                                Long.class,
                                tenant))
                .isZero();
        assertThat(
                        adminJdbc.queryForObject(
                                "select count(*) from "
                                        + schema
                                        + ".receipt_pin_attempts where tenant_id=?",
                                Long.class,
                                tenant))
                .isZero();
    }

    @Test
    void approverLookupRequiresScopeAndValidPagination() {
        TenantContextHolder.clear();
        assertThatThrownBy(() -> tx.execute(t -> service.approvers(0, 20)))
                .isInstanceOf(AccessDeniedException.class);
        TenantContextHolder.setTenantId(tenant);
        assertThatThrownBy(() -> tx.execute(t -> service.approvers(0, 20)))
                .isInstanceOf(AccessDeniedException.class);
        setScope();
        for (int[] page : new int[][] {{-1, 20}, {0, 0}, {0, 101}}) {
            assertThatThrownBy(() -> tx.execute(t -> service.approvers(page[0], page[1])))
                    .isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void approverLookupRejectsBypassDatabaseRole() {
        var privileged =
                new ReceiptApprovalService(
                        users, encoder, adminJdbc, new ReceiptApproverRepository(adminJdbc));
        assertThatThrownBy(() -> privileged.approvers(0, 20))
                .isInstanceOf(ReceiptApprovalUnavailableException.class);
    }
}
