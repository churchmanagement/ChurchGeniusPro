package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.UserUiPreference;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserUiPreferenceRepository extends JpaRepository<UserUiPreference, Long> {
    Optional<UserUiPreference> findByClientIdAndUserRefAndPrefKey(String clientId, String userRef, String prefKey);
}
