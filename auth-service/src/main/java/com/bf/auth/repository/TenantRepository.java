package com.bf.auth.repository;

import com.bf.auth.entity.Tenant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TenantRepository extends JpaRepository<Tenant, UUID> {

    boolean existsByTenantCode(String tenantCode);

    Optional<Tenant> findByTenantCode(String tenantCode);

    List<Tenant> findAllByOwnerId(UUID ownerId);
}
