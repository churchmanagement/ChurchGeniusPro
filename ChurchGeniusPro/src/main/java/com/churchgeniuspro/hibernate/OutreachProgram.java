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
 * One outreach or missions program a church runs (2026-12-13, Outreach &amp; Missions): a food
 * pantry, benevolence, housing help, a prison or recovery ministry, and so on. New table.
 *
 * <p>Outreach &amp; Missions records what the MINISTRY did, never who was helped: no table in
 * this feature has a column for a recipient's name, contact details, health, addiction,
 * criminal record, income, identity number or immigration status.
 */
@Data
@Entity
@Table(name = "outreach_program")
public class OutreachProgram {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** One of {@code OutreachService.PROGRAM_TYPES}. */
    @Column(name = "program_type", nullable = false, length = 30)
    private String programType;

    @Column(name = "name", nullable = false, length = 150)
    private String name;

    @Column(name = "description", length = 500)
    private String description;

    /** The fund this program is paid from, as the church names it. Informational. */
    @Column(name = "fund_name", length = 150)
    private String fundName;

    /** Days that should pass before the same reference label is helped again. Null = no check. */
    @Column(name = "repeat_days")
    private Integer repeatDays;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
