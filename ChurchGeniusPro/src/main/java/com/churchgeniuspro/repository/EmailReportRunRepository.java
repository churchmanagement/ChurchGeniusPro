package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.EmailReportRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmailReportRunRepository extends JpaRepository<EmailReportRun, Long> {

    List<EmailReportRun> findTop30ByOrderByRunDateDescIdDesc();
}
