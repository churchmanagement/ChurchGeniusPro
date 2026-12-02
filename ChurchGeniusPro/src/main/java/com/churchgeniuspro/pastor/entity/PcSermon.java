package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One sermon in Pastor's Corner. Owned by exactly one login ({@code owner_login_id} = signup.id);
 * every query filters by church AND owner, except a sermon its owner marked
 * {@link #VIS_STAFF} ("Shared with church staff"), which other logins of the same church with the
 * View Shared Sermons permission may read. Soft-deleted ({@code deleted_at}), so archive / restore
 * never lose work.
 */
@Data
@Entity
@Table(name = "pc_sermon", indexes = {
        @Index(name = "ix_pc_sermon_owner", columnList = "app_client_id, owner_login_id, updated_at"),
        @Index(name = "ix_pc_sermon_preach", columnList = "app_client_id, owner_login_id, preach_date"),
        @Index(name = "ix_pc_sermon_shared", columnList = "app_client_id, visibility")
})
public class PcSermon {

    public static final String STATUS_DRAFT    = "DRAFT";
    public static final String STATUS_READY    = "READY";
    public static final String STATUS_PREACHED = "PREACHED";
    public static final String STATUS_ARCHIVED = "ARCHIVED";

    public static final String VIS_PRIVATE = "PRIVATE";
    public static final String VIS_STAFF   = "STAFF";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "owner_login_id", nullable = false, updatable = false)
    private Long ownerLoginId;

    @Column(name = "owner_name", length = 200)
    private String ownerName;

    @Column(name = "title", nullable = false, length = 300)
    private String title;

    @Column(name = "subject", length = 300)
    private String subject;

    /** Main Bible reference as shown, e.g. "John 3:16-18 (KJV)". Structured copies live in pc_sermon_ref. */
    @Column(name = "main_ref", length = 120)
    private String mainRef;

    @ColumnDefault("'DRAFT'")
    @Column(name = "status", nullable = false, length = 12)
    private String status = STATUS_DRAFT;

    @ColumnDefault("'PRIVATE'")
    @Column(name = "visibility", nullable = false, length = 10)
    private String visibility = VIS_PRIVATE;

    @Column(name = "preach_date")
    private LocalDate preachDate;

    @Column(name = "preacher_name", length = 200)
    private String preacherName;

    @Column(name = "preacher_member_id")
    private Long preacherMemberId;

    @Column(name = "series_id")
    private Long seriesId;

    /** An EXISTING church event or meeting occurrence (Pastor's Corner never creates calendar events). */
    @Column(name = "event_id")
    private Long eventId;

    @Column(name = "meeting_id")
    private Long meetingId;

    @Column(name = "occurrence_date")
    private LocalDate occurrenceDate;

    @Column(name = "prep_deadline")
    private LocalDate prepDeadline;

    @Column(name = "est_minutes")
    private Integer estMinutes;

    @ColumnDefault("false")
    @Column(name = "favorite", nullable = false)
    private boolean favorite = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** The status a sermon had when it was archived, so "Restore" puts it back as it was. */
    @Column(name = "status_before_archive", length = 12)
    private String statusBeforeArchive;

    /** When the meaning-search index (pc_chunk) was last built from this sermon; null = needs (re)indexing. */
    @Column(name = "embedded_at")
    private LocalDateTime embeddedAt;

    @Column(name = "archived_at")
    private LocalDateTime archivedAt;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    /** Optimistic lock: two devices editing the same sermon never overwrite each other silently. */
    @Version
    @ColumnDefault("0")
    @Column(name = "row_version", nullable = false)
    private Long rowVersion = 0L;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (updatedAt == null) updatedAt = createdAt;
    }
}
