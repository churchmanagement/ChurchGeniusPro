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
 * One staff login's choices for the scheduled email reports (2026-12-25).
 *
 * <p>A row exists only for a login that changed something. No row means the defaults:
 * every report the login is eligible for is on, on the church's default days, sent to
 * the login's registered email. The delivery-day columns stay null until the login
 * picks its own day.
 */
@Entity
@Table(name = "email_report_setting",
       uniqueConstraints = @UniqueConstraint(name = "uq_email_report_setting", columnNames = {"app_client_id", "app_user_id"}))
@Getter @Setter
public class EmailReportSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "app_user_id", nullable = false)
    private Integer appUserId;

    @ColumnDefault("true") @Column(name = "admin_daily", nullable = false)
    private boolean adminDaily = true;
    @ColumnDefault("true") @Column(name = "admin_weekly", nullable = false)
    private boolean adminWeekly = true;
    @ColumnDefault("true") @Column(name = "admin_monthly", nullable = false)
    private boolean adminMonthly = true;
    @ColumnDefault("true") @Column(name = "admin_yearly", nullable = false)
    private boolean adminYearly = true;

    @ColumnDefault("true") @Column(name = "acct_daily", nullable = false)
    private boolean acctDaily = true;
    @ColumnDefault("true") @Column(name = "acct_weekly", nullable = false)
    private boolean acctWeekly = true;
    @ColumnDefault("true") @Column(name = "acct_monthly", nullable = false)
    private boolean acctMonthly = true;
    @ColumnDefault("true") @Column(name = "acct_yearly", nullable = false)
    private boolean acctYearly = true;

    /** 1 = Monday … 7 = Sunday; null = the church's default day. */
    @Column(name = "weekly_day")
    private Integer weeklyDay;
    /** 1–28; null = the church's default day. */
    @Column(name = "monthly_day")
    private Integer monthlyDay;
    @Column(name = "yearly_month")
    private Integer yearlyMonth;
    @Column(name = "yearly_day")
    private Integer yearlyDay;

    /** A verified address other than the registered one; null = the registered email. */
    @Column(name = "delivery_email", length = 320)
    private String deliveryEmail;
    /** An address waiting for its verification code; never used for delivery. */
    @Column(name = "pending_email", length = 320)
    private String pendingEmail;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
