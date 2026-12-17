package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenInbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface KitchenInboxRepository extends JpaRepository<KitchenInbox, UUID> {

    Optional<KitchenInbox> findByEventId(UUID eventId);

    @Query(value = """
            SELECT 1
            FROM pg_advisory_xact_lock(:lockKey)
            """, nativeQuery = true)
    int acquireReceiptLock(@Param("lockKey") long lockKey);
}
