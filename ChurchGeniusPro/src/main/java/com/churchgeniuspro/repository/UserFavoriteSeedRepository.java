package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.UserFavoriteSeed;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserFavoriteSeedRepository extends JpaRepository<UserFavoriteSeed, Long> {

    boolean existsByClientIdAndUserRef(String clientId, String userRef);
}
