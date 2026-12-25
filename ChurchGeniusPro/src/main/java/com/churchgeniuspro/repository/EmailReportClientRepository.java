package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.EmailReportClient;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface EmailReportClientRepository extends JpaRepository<EmailReportClient, Long> {

    Optional<EmailReportClient> findByAppClientId(String appClientId);

    List<EmailReportClient> findByPilotTrueOrderByAppClientIdAsc();

    List<EmailReportClient> findByLimitExemptTrueOrderByAppClientIdAsc();
}
