package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSeries;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

/** Pastor's Corner storage. Queries added with the features that use them always filter by church and owner. */
public interface PcSeriesRepository extends JpaRepository<PcSeries, Long> {

    List<PcSeries> findByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullOrderByNameAsc(String appClientId, Long ownerLoginId);

    Optional<PcSeries> findByIdAndAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(Long id, String appClientId, Long ownerLoginId);

    /** A series' name for a sermon another login shared — church-scoped. */
    Optional<PcSeries> findByIdAndAppClientId(Long id, String appClientId);
}
