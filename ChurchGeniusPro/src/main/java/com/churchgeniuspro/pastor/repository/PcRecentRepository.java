package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcRecent;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcRecentRepository extends JpaRepository<PcRecent, Long> {

    Optional<PcRecent> findByAppClientIdAndOwnerLoginIdAndSermonId(String appClientId, Long ownerLoginId, Long sermonId);

    List<PcRecent> findByAppClientIdAndOwnerLoginIdOrderByViewedAtDesc(String appClientId, Long ownerLoginId);
}
