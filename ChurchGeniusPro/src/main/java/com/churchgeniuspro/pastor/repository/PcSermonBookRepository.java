package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSermonBook;
import org.springframework.data.jpa.repository.JpaRepository;

/** Pastor's Corner storage. Reads use the services' church- and owner-scoped JDBC or finder methods. */
public interface PcSermonBookRepository extends JpaRepository<PcSermonBook, Long> {
}
