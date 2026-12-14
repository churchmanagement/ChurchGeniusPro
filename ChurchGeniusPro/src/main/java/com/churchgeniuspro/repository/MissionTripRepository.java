package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.MissionTrip;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MissionTripRepository extends JpaRepository<MissionTrip, Long> {
    List<MissionTrip> findByAppClientIdOrderByStartDateDescIdDesc(String appClientId);
    Optional<MissionTrip> findByIdAndAppClientId(Long id, String appClientId);
}
