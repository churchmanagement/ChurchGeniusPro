package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

/**
 * Per-church switches for the scheduled email reports, set only by the Service Admin
 * (2026-12-25). No row means: not in the pilot, not exempt from the per-day limit, and
 * the standard default days.
 */
@Entity
@Table(name = "email_report_client",
       uniqueConstraints = @UniqueConstraint(name = "uq_email_report_client", columnNames = {"app_client_id"}))
@Getter @Setter
public class EmailReportClient {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** Reports are on for this church while the platform switch is set to "pilot". */
    @ColumnDefault("false") @Column(name = "pilot", nullable = false)
    private boolean pilot;

    /** The per-day limit does not apply to this church. */
    @ColumnDefault("false") @Column(name = "limit_exempt", nullable = false)
    private boolean limitExempt;

    /** The default delivery days assigned to this church; null = the standard default. */
    @Column(name = "weekly_day")
    private Integer weeklyDay;
    @Column(name = "monthly_day")
    private Integer monthlyDay;
    @Column(name = "yearly_month")
    private Integer yearlyMonth;
    @Column(name = "yearly_day")
    private Integer yearlyDay;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
