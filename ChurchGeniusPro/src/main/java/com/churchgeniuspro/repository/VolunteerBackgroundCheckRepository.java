package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.VolunteerBackgroundCheck;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface VolunteerBackgroundCheckRepository extends JpaRepository<VolunteerBackgroundCheck, Long> {

    List<VolunteerBackgroundCheck> findByAppClientId(String appClientId);

    Optional<VolunteerBackgroundCheck> findByAppClientIdAndFamilyMemberId(String appClientId, Integer familyMemberId);
}
