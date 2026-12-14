package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.OutreachProgram;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutreachProgramRepository extends JpaRepository<OutreachProgram, Long> {
    List<OutreachProgram> findByAppClientIdOrderByNameAsc(String appClientId);
    Optional<OutreachProgram> findByIdAndAppClientId(Long id, String appClientId);
}
