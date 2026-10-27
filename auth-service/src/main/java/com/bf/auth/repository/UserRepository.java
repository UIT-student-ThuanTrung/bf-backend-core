package com.bf.auth.repository;

import com.bf.auth.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    boolean existsByEmail(String email);

    boolean existsByPhone(String phone);

    Optional<User> findByEmail(String email);

    Optional<User> findByPhone(String phone);

    boolean existsByTenantIdAndUsernameIgnoreCase(UUID tenantId, String username);

    Optional<User> findByTenantIdAndUsernameIgnoreCase(UUID tenantId, String username);

    boolean existsByRoleCode(String roleCode);

    Optional<User> findByEmailAndRoleCode(String email, String roleCode);

    Optional<User> findByUsernameAndRoleCode(String username, String roleCode);
}
