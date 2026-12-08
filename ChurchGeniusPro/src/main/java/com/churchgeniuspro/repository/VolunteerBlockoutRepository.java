package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.VolunteerBlockout;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface VolunteerBlockoutRepository extends JpaRepository<VolunteerBlockout, Long> {

    Optional<VolunteerBlockout> findByIdAndAppClientId(Long id, String appClientId);

    /** A member's current and future unavailable dates, soonest first. */
    List<VolunteerBlockout> findByAppClientIdAndFamilyMemberIdAndDeleteFlagFalseAndEndDateGreaterThanEqualOrderByStartDateAsc(
            String appClientId, Integer familyMemberId, LocalDate from);

    /** Every current and future unavailable date of the church, soonest first. */
    List<VolunteerBlockout> findByAppClientIdAndDeleteFlagFalseAndEndDateGreaterThanEqualOrderByStartDateAsc(
            String appClientId, LocalDate from);
}
