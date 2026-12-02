package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSermonVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcSermonVersionRepository extends JpaRepository<PcSermonVersion, Long> {

    Optional<PcSermonVersion> findTopByAppClientIdAndSermonIdOrderByVersionNoDesc(String appClientId, Long sermonId);

    List<PcSermonVersion> findByAppClientIdAndSermonIdOrderByVersionNoDesc(String appClientId, Long sermonId);

    Optional<PcSermonVersion> findByIdAndAppClientIdAndSermonId(Long id, String appClientId, Long sermonId);
}
