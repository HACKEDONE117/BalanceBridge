package com.reconciliation.repository;

import com.reconciliation.model.IntegrationConfig;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface IntegrationConfigRepository extends MongoRepository<IntegrationConfig, String> {
    Optional<IntegrationConfig> findByUserIdAndSoftwareType(String userId, String softwareType);
    Optional<IntegrationConfig> findByAgentToken(String agentToken);
}
