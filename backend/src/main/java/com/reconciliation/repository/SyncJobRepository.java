package com.reconciliation.repository;

import com.reconciliation.model.SyncJob;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;
import java.util.Optional;

public interface SyncJobRepository extends MongoRepository<SyncJob, String> {
    List<SyncJob> findTop50ByUserIdOrderByCreatedAtDesc(String userId);
    List<SyncJob> findByReconciliationIdOrderByCreatedAtDesc(String reconciliationId);
    Optional<SyncJob> findFirstByUserIdAndStatusOrderByCreatedAtAsc(String userId, String status);
}
