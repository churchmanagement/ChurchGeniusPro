package com.churchgeniuspro.repository;

import com.churchgeniuspro.hibernate.EmailDesign;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface EmailDesignRepository extends JpaRepository<EmailDesign, Long> {

    /** One design, only if it belongs to this church. */
    Optional<EmailDesign> findByIdAndAppClientId(Long id, String appClientId);

    long countByAppClientId(String appClientId);

    /** The list for "My designs": id, name and date only, never the design itself (it can hold images). */
    @Query("select d.id, d.name, d.updatedAt from EmailDesign d where d.appClientId = :c order by d.updatedAt desc")
    List<Object[]> summariesFor(@Param("c") String appClientId);
}
