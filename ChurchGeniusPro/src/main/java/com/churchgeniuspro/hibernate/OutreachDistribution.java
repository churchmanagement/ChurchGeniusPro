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
 * One thing a program gave or did on one day (2026-12-13): what, how much, its value and how
 * many households and individuals were served — as counts. New table.
 *
 * <p>There is deliberately no recipient here. {@link #referenceLabel} is an optional label the
 * church makes up (for example a case number from its own paper file) so the "helped again too
 * soon" check can work without this application holding a name.
 */
@Data
@Entity
@Table(name = "outreach_distribution")
public class OutreachDistribution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "program_id", nullable = false)
    private Long programId;

    @Column(name = "given_on", nullable = false)
    private LocalDate givenOn;

    /** One of {@code OutreachService.CATEGORIES}. */
    @Column(name = "category", nullable = false, length = 30)
    private String category;

    /** What was given, in the church's words ("Grocery boxes", "Utility bill help"). */
    @Column(name = "item", length = 200)
    private String item;

    @Column(name = "quantity", precision = 12, scale = 2)
    private BigDecimal quantity;

    @Column(name = "unit", length = 30)
    private String unit;

    /** Dollar value of what was given. */
    @Column(name = "amount_value", precision = 12, scale = 2)
    private BigDecimal amountValue;

    @Column(name = "households")
    private Integer households;

    @Column(name = "individuals")
    private Integer individuals;

    @Column(name = "volunteers")
    private Integer volunteers;

    @Column(name = "volunteer_hours", precision = 8, scale = 2)
    private BigDecimal volunteerHours;

    /** The church's own label for its paper file. Never a name. */
    @Column(name = "reference_label", length = 60)
    private String referenceLabel;

    /** Pantry item this came out of, when the church tracks stock. */
    @Column(name = "stock_item_id")
    private Long stockItemId;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
