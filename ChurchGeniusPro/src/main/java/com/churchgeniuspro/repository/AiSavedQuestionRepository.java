package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.AiSavedQuestion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiSavedQuestionRepository extends JpaRepository<AiSavedQuestion, Long> {

    List<AiSavedQuestion> findByAppClientIdAndOwnerKeyOrderByIdDesc(String appClientId, String ownerKey);

    Optional<AiSavedQuestion> findByIdAndAppClientIdAndOwnerKey(Long id, String appClientId, String ownerKey);

    long countByAppClientIdAndOwnerKey(String appClientId, String ownerKey);
}
