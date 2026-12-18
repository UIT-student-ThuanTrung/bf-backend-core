package com.bf.auth.repository;

import com.bf.auth.entity.User;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> lockById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.roleCode = 'SUPER_ADMIN' and u.email = :identifier")
    Optional<User> lockPlatformAccountByEmail(@Param("identifier") String identifier);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.roleCode = 'SUPER_ADMIN' and u.username = :identifier")
    Optional<User> lockPlatformAccountByUsername(@Param("identifier") String identifier);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.roleCode = 'OWNER' and u.email = :identifier")
    Optional<User> lockOwnerByEmail(@Param("identifier") String identifier);

    boolean existsByEmail(String email);

    boolean existsByPhone(String phone);

    Optional<User> findByEmail(String email);

    Optional<User> findByPhone(String phone);

    boolean existsByTenantIdAndUsernameIgnoreCase(UUID tenantId, String username);

    Optional<User> findByTenantIdAndUsernameIgnoreCase(UUID tenantId, String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select u from User u where u.tenantId = :tenant and lower(u.username) ="
                    + " lower(:username)")
    Optional<User> lockStaffLogin(
            @Param("tenant") UUID tenantId, @Param("username") String username);

    boolean existsByRoleCode(String roleCode);

    Optional<User> findByEmailAndRoleCode(String email, String roleCode);

    Optional<User> findByUsernameAndRoleCode(String username, String roleCode);

    List<User> findAllByTenantIdAndRoleCodeInOrderByCreatedAtDesc(
            UUID tenantId, Collection<String> roleCodes);

    List<User> findAllByTenantIdAndBranchIdAndRoleCodeInOrderByCreatedAtDesc(
            UUID tenantId, UUID branchId, Collection<String> roleCodes);
}
