package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSermonRef;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcSermonRefRepository extends JpaRepository<PcSermonRef, Long> {

    List<PcSermonRef> findByAppClientIdAndSermonIdOrderByIdAsc(String appClientId, Long sermonId);

    void deleteByAppClientIdAndSermonId(String appClientId, Long sermonId);
}
