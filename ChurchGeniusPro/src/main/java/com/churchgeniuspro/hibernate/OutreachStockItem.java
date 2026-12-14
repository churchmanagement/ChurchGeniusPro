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
 * One kind of donated goods a church keeps on its pantry shelf (2026-12-13). New table.
 */
@Data
@Entity
@Table(name = "outreach_stock_item")
public class OutreachStockItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "name", nullable = false, length = 150)
    private String name;

    @Column(name = "unit", length = 30)
    private String unit;

    /** "Running low" is shown at or below this many. Null = never. */
    @Column(name = "low_level", precision = 12, scale = 2)
    private BigDecimal lowLevel;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
