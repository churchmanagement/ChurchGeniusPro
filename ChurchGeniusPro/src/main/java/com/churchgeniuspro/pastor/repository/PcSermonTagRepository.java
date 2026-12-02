package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSermonTag;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcSermonTagRepository extends JpaRepository<PcSermonTag, Long> {

    List<PcSermonTag> findByAppClientIdAndSermonId(String appClientId, Long sermonId);

    void deleteByAppClientIdAndSermonId(String appClientId, Long sermonId);
}
