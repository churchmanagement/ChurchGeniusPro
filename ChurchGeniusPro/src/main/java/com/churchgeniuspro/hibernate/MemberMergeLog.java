package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * The record of one "merge duplicate people" action (2026-12-07): who was kept, who
 * was removed, how many rows of each kind moved, and which blank details were filled.
 *
 * <p>The removed person is only soft-deleted, so together with this row a merge can be
 * reversed by hand. Rows are never updated or deleted by the application.
 */
@Data
@Entity
@Table(name = "member_merge_log")
public class MemberMergeLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "kept_member_id", nullable = false)
    private Integer keptMemberId;

    @Column(name = "removed_member_id", nullable = false)
    private Integer removedMemberId;

    @Column(name = "kept_name", length = 300)
    private String keptName;

    @Column(name = "removed_name", length = 300)
    private String removedName;

    /** JSON: {"income.member_id": 12, "group_member.family_member_id": 2, …} — only what moved. */
    @Column(name = "moved_json", columnDefinition = "TEXT")
    private String movedJson;

    /** JSON: the kept person's blank fields that were filled from the removed one, e.g. ["phone","city"]. */
    @Column(name = "filled_json", columnDefinition = "TEXT")
    private String filledJson;

    /** True when the removed person was the only one in their family and the family was removed too. */
    @Column(name = "family_removed", nullable = false)
    private boolean familyRemoved;

    @Column(name = "removed_family_id")
    private Integer removedFamilyId;

    @Column(name = "merged_by", length = 150)
    private String mergedBy;

    @Column(name = "merged_at", nullable = false)
    private LocalDateTime mergedAt;
}
