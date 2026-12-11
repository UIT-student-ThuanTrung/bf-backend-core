package com.bf.auth.multitenancy;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.UserRepository;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.multitenancy.TenantFilterAspect;

import jakarta.persistence.EntityManager;

import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName(
        "Integration Test: Kiểm thử Hibernate @Filter tự động chèn WHERE tenant_id = ? trên H2"
                + " Database")
class HibernateTenantFilterIntegrationTest {

    @Autowired private UserRepository userRepository;

    @Autowired private EntityManager entityManager;

    private UUID tenantIdA;
    private UUID tenantIdB;
    private UUID userIdA;
    private UUID userIdB;

    @BeforeEach
    void setUp() {
        tenantIdA = UUID.randomUUID();
        tenantIdB = UUID.randomUUID();

        // Seed dữ liệu 2 tenant khác nhau
        User userA1 =
                User.builder()
                        .tenantId(tenantIdA)
                        .username("cashier_a1")
                        .fullName("Thu Ngân A1")
                        .status(UserStatus.ACTIVE)
                        .build();

        User userA2 =
                User.builder()
                        .tenantId(tenantIdA)
                        .username("kitchen_a2")
                        .fullName("Bếp A2")
                        .status(UserStatus.ACTIVE)
                        .build();

        User userB1 =
                User.builder()
                        .tenantId(tenantIdB)
                        .username("cashier_b1")
                        .fullName("Thu Ngân B1")
                        .status(UserStatus.ACTIVE)
                        .build();

        userRepository.saveAll(List.of(userA1, userA2, userB1));
        userIdA = userA1.getId();
        userIdB = userB1.getId();
        userRepository.flush();
        entityManager.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        Session session = entityManager.unwrap(Session.class);
        if (session.getEnabledFilter(TenantFilterAspect.FILTER_NAME) != null) {
            session.disableFilter(TenantFilterAspect.FILTER_NAME);
        }
    }

    @Test
    void primaryKeyLoadsRespectTenantScopeAndExplicitSystemLookup() {
        TenantContextHolder.setTenantId(tenantIdA);
        assertThat(userRepository.findById(userIdA)).isPresent();
        assertThat(userRepository.findById(userIdB)).isEmpty();

        entityManager.clear();
        assertThat(TenantContextHolder.executeAsSystem(() -> userRepository.findById(userIdB)))
                .isPresent();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenantIdA);
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName(
            "IT-01: Khi kích hoạt filter với tenantIdA, query findAll() tự động chèn WHERE"
                    + " tenant_id = ? và chỉ thấy 2 user của Tenant A")
    void findAll_WhenFilterEnabledForTenantA_ReturnsOnlyTenantAUsers() {
        TenantContextHolder.setTenantId(tenantIdA);
        Session session = entityManager.unwrap(Session.class);
        session.enableFilter(TenantFilterAspect.FILTER_NAME)
                .setParameter(TenantFilterAspect.PARAM_TENANT_ID, tenantIdA);

        List<User> results = userRepository.findAll();

        assertThat(results)
                .hasSize(2)
                .allMatch(u -> tenantIdA.equals(u.getTenantId()))
                .extracting(User::getUsername)
                .containsExactlyInAnyOrder("cashier_a1", "kitchen_a2");
    }

    @Test
    @DisplayName(
            "IT-02: Khi kích hoạt filter với tenantIdB, query findAll() chỉ thấy 1 user của Tenant"
                    + " B")
    void findAll_WhenFilterEnabledForTenantB_ReturnsOnlyTenantBUsers() {
        TenantContextHolder.setTenantId(tenantIdB);
        Session session = entityManager.unwrap(Session.class);
        session.enableFilter(TenantFilterAspect.FILTER_NAME)
                .setParameter(TenantFilterAspect.PARAM_TENANT_ID, tenantIdB);

        List<User> results = userRepository.findAll();

        assertThat(results)
                .hasSize(1)
                .allMatch(u -> tenantIdB.equals(u.getTenantId()))
                .extracting(User::getUsername)
                .containsExactly("cashier_b1");
    }

    @Test
    @DisplayName(
            "IT-03: Khi vô hiệu hóa filter (System Scope), query findAll() thấy toàn bộ 3 user của"
                    + " cả 2 tenant")
    void findAll_WhenFilterDisabled_ReturnsAllUsers() {
        Session session = entityManager.unwrap(Session.class);
        if (session.getEnabledFilter(TenantFilterAspect.FILTER_NAME) != null) {
            session.disableFilter(TenantFilterAspect.FILTER_NAME);
        }

        List<User> results = userRepository.findAll();

        assertThat(results).hasSize(3);
    }

    @Test
    @DisplayName(
            "IT-04: TenantEntityListener tự động gán tenantId từ TenantContext khi lưu Entity mới")
    void save_WhenTenantInContext_AutoPopulatesTenantId() {
        UUID newTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(newTenantId);

        User newUser = new User();
        newUser.setUsername("new_staff");
        newUser.setFullName("Nhân Viên Mới");

        User savedUser = userRepository.saveAndFlush(newUser);
        entityManager.clear();

        User retrievedUser = userRepository.findById(savedUser.getId()).orElseThrow();
        assertThat(retrievedUser.getTenantId()).isEqualTo(newTenantId);
    }
}
