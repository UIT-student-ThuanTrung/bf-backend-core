package com.bf.auth.repository;

import com.bf.auth.entity.UserRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface UserRoleRepository extends JpaRepository<UserRole, UUID> {

    boolean existsByUserIdAndRoleId(UUID userId, UUID roleId);

    List<UserRole> findByUserId(UUID userId);

    List<UserRole> findByTenantIdAndUserId(UUID tenantId, UUID userId);

    @Query("SELECT r.roleCode FROM UserRole ur, Role r WHERE ur.roleId = r.id AND ur.userId = :userId")
    List<String> findRoleCodesByUserId(@Param("userId") UUID userId);
}
