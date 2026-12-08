package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Where a volunteer's background check stands (2026-12-08). One row per church and person.
 *
 * <p>Tracking only: the outcome status and its dates. The report itself, its findings and
 * any identity numbers are deliberately NOT stored here — the church keeps those with
 * whoever ran the check. New table.
 */
@Data
@Entity
@Table(name = "volunteer_background_check",
       uniqueConstraints = @UniqueConstraint(name = "uq_volunteer_background_check", columnNames = { "app_client_id", "family_member_id" }))
public class VolunteerBackgroundCheck {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "family_member_id", nullable = false)
    private Integer familyMemberId;

    /** NOT_STARTED | REQUESTED | IN_PROGRESS | CLEARED | NEEDS_REVIEW. "Expired" is worked out from {@link #expiryDate}. */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    /** Who ran the check, as the church wrote it. */
    @Column(name = "provider", length = 200)
    private String provider;

    @Column(name = "check_date")
    private LocalDate checkDate;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
