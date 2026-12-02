package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcFavoriteRef;
import org.springframework.data.jpa.repository.JpaRepository;

/** Pastor's Corner storage. Reads use the services' church- and owner-scoped JDBC or finder methods. */
public interface PcFavoriteRefRepository extends JpaRepository<PcFavoriteRef, Long> {
}
