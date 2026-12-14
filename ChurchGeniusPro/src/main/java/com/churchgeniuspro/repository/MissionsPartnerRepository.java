package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.MissionsPartner;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MissionsPartnerRepository extends JpaRepository<MissionsPartner, Long> {
    List<MissionsPartner> findByAppClientIdOrderByNameAsc(String appClientId);
    Optional<MissionsPartner> findByIdAndAppClientId(Long id, String appClientId);
}
