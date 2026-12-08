package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.WorshipChart;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WorshipChartRepository extends JpaRepository<WorshipChart, Long> {

    List<WorshipChart> findByClientIdOrderByTitleAsc(String clientId);

    Optional<WorshipChart> findByIdAndClientId(Long id, String clientId);

    Optional<WorshipChart> findByClientIdAndTitleKey(String clientId, String titleKey);
}
