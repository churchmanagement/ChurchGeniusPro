package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.CareListSubscription;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CareListSubscriptionRepository extends JpaRepository<CareListSubscription, Long> {

    Optional<CareListSubscription> findByAppClientIdAndAppUserId(String appClientId, Integer appUserId);

    boolean existsByAppClientIdAndAppUserId(String appClientId, Integer appUserId);
}
