package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.MissionTripParticipant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MissionTripParticipantRepository extends JpaRepository<MissionTripParticipant, Long> {
    List<MissionTripParticipant> findByAppClientIdOrderByNameAsc(String appClientId);
    List<MissionTripParticipant> findByAppClientIdAndTripId(String appClientId, Long tripId);
    Optional<MissionTripParticipant> findByIdAndAppClientId(Long id, String appClientId);
}
