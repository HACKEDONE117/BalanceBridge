package com.reconciliation.repository;

import com.reconciliation.model.LedgerMappingRule;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface LedgerMappingRuleRepository extends MongoRepository<LedgerMappingRule, String> {
    List<LedgerMappingRule> findByUserIdOrderByCreatedAtDesc(String userId);
}
