package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcTag;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcTagRepository extends JpaRepository<PcTag, Long> {

    List<PcTag> findByAppClientIdAndOwnerLoginIdOrderByNameAsc(String appClientId, Long ownerLoginId);

    Optional<PcTag> findByAppClientIdAndOwnerLoginIdAndNameIgnoreCase(String appClientId, Long ownerLoginId, String name);

    List<PcTag> findByAppClientIdAndIdIn(String appClientId, java.util.Collection<Long> ids);
}
