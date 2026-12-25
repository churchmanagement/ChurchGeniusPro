package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.EmailReportSetting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface EmailReportSettingRepository extends JpaRepository<EmailReportSetting, Long> {

    Optional<EmailReportSetting> findByAppClientIdAndAppUserId(String appClientId, Integer appUserId);
}
