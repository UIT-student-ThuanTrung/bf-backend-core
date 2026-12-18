package com.bf.auth.repository;

import com.bf.auth.entity.BranchBankHubConnection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BranchBankHubConnectionRepository extends JpaRepository<BranchBankHubConnection, UUID> {
    Optional<BranchBankHubConnection> findByTenantIdAndBranchIdAndSandbox(UUID tenant, UUID branch, boolean sandbox);
}
