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
 * Goods coming in to or going out of the pantry shelf (2026-12-13). New table. What is on hand
 * is the sum of the IN rows less the OUT rows; nothing is stored twice.
 */
@Data
@Entity
@Table(name = "outreach_stock_move")
public class OutreachStockMove {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "moved_on", nullable = false)
    private LocalDate movedOn;

    /** IN | OUT */
    @Column(name = "direction", nullable = false, length = 3)
    private String direction;

    @Column(name = "quantity", nullable = false, precision = 12, scale = 2)
    private BigDecimal quantity;

    /** Where it came from or went ("Harvest drive", "Thursday pantry"). */
    @Column(name = "source", length = 200)
    private String source;

    /** Set when this OUT row was made by recording a distribution; removed with it. */
    @Column(name = "distribution_id")
    private Long distributionId;

    @Column(name = "created_by", length = 150)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
