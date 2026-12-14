package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A missionary or partner organization the church supports (2026-12-13). New table.
 */
@Data
@Entity
@Table(name = "missions_partner")
public class MissionsPartner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** One of {@code OutreachService.PARTNER_TYPES}. */
    @Column(name = "partner_type", nullable = false, length = 30)
    private String partnerType;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    /** Where they serve ("Kenya", "Kansas City"). */
    @Column(name = "region", length = 150)
    private String region;

    @Column(name = "monthly_commitment", precision = 12, scale = 2)
    private BigDecimal monthlyCommitment;

    @Column(name = "start_date")
    private LocalDate startDate;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
