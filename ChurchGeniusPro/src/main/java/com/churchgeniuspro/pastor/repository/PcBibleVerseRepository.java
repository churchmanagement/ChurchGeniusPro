package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcBibleVerse;
import org.springframework.data.jpa.repository.JpaRepository;

/** Pastor's Corner storage. Reads use the services' church- and owner-scoped JDBC or finder methods. */
public interface PcBibleVerseRepository extends JpaRepository<PcBibleVerse, Long> {
}
