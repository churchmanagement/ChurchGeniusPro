package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.UserNavHidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface UserNavHiddenRepository extends JpaRepository<UserNavHidden, Long> {
    List<UserNavHidden> findByClientIdAndUserRefOrderByIdAsc(String clientId, String userRef);
}
