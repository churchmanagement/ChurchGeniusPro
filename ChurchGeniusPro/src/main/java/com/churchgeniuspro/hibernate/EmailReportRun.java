package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Totals of one overnight run of the scheduled email reports, for the Service Admin
 * (2026-12-25). Platform-wide: counts only, no church and no recipient.
 */
@Entity
@Table(name = "email_report_run", indexes = @Index(name = "idx_email_report_run_date", columnList = "run_date"))
@Getter @Setter
public class EmailReportRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_date", nullable = false)
    private LocalDate runDate;

    @ColumnDefault("0") @Column(name = "built", nullable = false)
    private int built;
    @ColumnDefault("0") @Column(name = "sent", nullable = false)
    private int sent;
    @ColumnDefault("0") @Column(name = "skipped", nullable = false)
    private int skipped;
    @ColumnDefault("0") @Column(name = "failed", nullable = false)
    private int failed;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
