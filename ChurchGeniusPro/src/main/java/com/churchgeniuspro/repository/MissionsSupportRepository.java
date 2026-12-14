package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.MissionsSupport;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface MissionsSupportRepository extends JpaRepository<MissionsSupport, Long> {
    List<MissionsSupport> findByAppClientIdOrderBySentOnDescIdDesc(String appClientId);
    List<MissionsSupport> findByAppClientIdAndSentOnBetween(String appClientId, LocalDate from, LocalDate to);
    Optional<MissionsSupport> findByIdAndAppClientId(Long id, String appClientId);
    long countByAppClientIdAndPartnerId(String appClientId, Long partnerId);
}
