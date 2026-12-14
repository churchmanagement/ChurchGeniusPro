package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One side-menu section or item a staff login chose to hide for itself (2026-12-13). New table.
 *
 * <p>A display choice only. It is never read by a page route, an API or the permission
 * checks: a hidden page still opens by its address, and showing it again needs no
 * administrator. {@code itemId} is the menu id from shell.js — a section ({@code accounting})
 * or one item inside it ({@code accounting/payroll}).
 */
@Data
@Entity
@Table(name = "user_nav_hidden",
       uniqueConstraints = @UniqueConstraint(name = "uq_user_nav_hidden", columnNames = { "client_id", "user_ref", "item_id" }))
public class UserNavHidden {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "client_id", nullable = false, length = 100)
    private String clientId;

    /** The login inside the church: {@code user:<username>} or {@code church:<id>}. */
    @Column(name = "user_ref", nullable = false, length = 200)
    private String userRef;

    @Column(name = "item_id", nullable = false, length = 100)
    private String itemId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
