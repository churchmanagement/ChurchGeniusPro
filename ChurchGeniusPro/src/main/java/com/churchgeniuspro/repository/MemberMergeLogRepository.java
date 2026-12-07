package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.MemberMergeLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MemberMergeLogRepository extends JpaRepository<MemberMergeLog, Long> {

    List<MemberMergeLog> findTop50ByAppClientIdOrderByMergedAtDesc(String appClientId);
}
