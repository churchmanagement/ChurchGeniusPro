package com.churchgeniuspro.pastor.repository;

import com.churchgeniuspro.pastor.entity.PcSermon;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/**
 * Every query carries the church AND the owning login — Pastor's Corner records are private to the
 * login that made them (decision 4, 2026-12-02). The only cross-login reads are of sermons marked
 * STAFF ("Shared with church staff"), and those never include the private-notes section.
 */
public interface PcSermonRepository extends JpaRepository<PcSermon, Long> {

    long countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(String appClientId, Long ownerLoginId);

    long countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndStatusIn(String appClientId, Long ownerLoginId, Collection<String> statuses);

    long countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndFavoriteTrue(String appClientId, Long ownerLoginId);

    @Query("select s from PcSermon s where s.appClientId = :cid and s.ownerLoginId = :owner and s.deletedAt is null "
         + "and s.status <> 'ARCHIVED' and s.preachDate >= :today order by s.preachDate asc, s.id asc")
    List<PcSermon> upcoming(@Param("cid") String cid, @Param("owner") Long owner, @Param("today") LocalDate today, Pageable page);

    @Query("select s from PcSermon s where s.appClientId = :cid and s.ownerLoginId = :owner and s.deletedAt is null "
         + "order by s.updatedAt desc, s.id desc")
    List<PcSermon> recentlyEdited(@Param("cid") String cid, @Param("owner") Long owner, Pageable page);

    @Query("select s from PcSermon s where s.appClientId = :cid and s.ownerLoginId = :owner and s.deletedAt is null "
         + "and s.status = 'DRAFT' and s.prepDeadline is not null and s.prepDeadline >= :today "
         + "order by s.prepDeadline asc, s.id asc")
    List<PcSermon> deadlines(@Param("cid") String cid, @Param("owner") Long owner, @Param("today") LocalDate today, Pageable page);

    /** Sermons OTHER logins of this church shared with church staff. */
    @Query("select count(s) from PcSermon s where s.appClientId = :cid and s.ownerLoginId <> :owner "
         + "and s.deletedAt is null and s.visibility = 'STAFF'")
    long countSharedByOthers(@Param("cid") String cid, @Param("owner") Long owner);

    /** Private sermons of OTHER logins — a count only; their content is never read (decision 5). */
    @Query("select count(s) from PcSermon s where s.appClientId = :cid and s.ownerLoginId <> :owner "
         + "and s.deletedAt is null and s.visibility = 'PRIVATE'")
    long countPrivateOfOthers(@Param("cid") String cid, @Param("owner") Long owner);

    /** Church-scoped lookup; the caller then applies the owner / shared rule (SermonService.readable). */
    Optional<PcSermon> findByIdAndAppClientId(Long id, String appClientId);

    List<PcSermon> findByAppClientIdAndOwnerLoginIdAndSeriesId(String appClientId, Long ownerLoginId, Long seriesId);
}
