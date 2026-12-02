package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcBook;
import org.springframework.data.jpa.repository.JpaRepository;

/** Pastor's Corner storage. Reads use the services' church- and owner-scoped JDBC or finder methods. */
public interface PcBookRepository extends JpaRepository<PcBook, Long> {
}
