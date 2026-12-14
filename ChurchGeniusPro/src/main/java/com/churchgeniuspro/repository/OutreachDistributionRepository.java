package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.OutreachDistribution;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface OutreachDistributionRepository extends JpaRepository<OutreachDistribution, Long> {
    List<OutreachDistribution> findByAppClientIdAndGivenOnBetweenOrderByGivenOnDescIdDesc(String appClientId, LocalDate from, LocalDate to);
    Optional<OutreachDistribution> findByIdAndAppClientId(Long id, String appClientId);
    long countByAppClientIdAndProgramId(String appClientId, Long programId);
    List<OutreachDistribution> findByAppClientIdAndProgramIdAndGivenOnBetween(String appClientId, Long programId, LocalDate from, LocalDate to);
}
