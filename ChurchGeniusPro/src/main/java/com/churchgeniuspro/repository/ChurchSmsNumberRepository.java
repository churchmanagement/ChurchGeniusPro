package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.ChurchSmsNumber;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ChurchSmsNumberRepository extends JpaRepository<ChurchSmsNumber, Long> {

    Optional<ChurchSmsNumber> findByAppClientId(String appClientId);

    Optional<ChurchSmsNumber> findByPhoneNumber(String phoneNumber);
}
