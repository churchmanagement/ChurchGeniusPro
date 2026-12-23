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
 * A small screen preference one login keeps for itself (2026-12-23). New table.
 *
 * <p>A display choice only, never read by a page route, an API or the permission checks.
 * First use: {@code ga-fab}, where that login dragged the minimized Genius Assistant launcher
 * ({@code {"fx":0..1,"fy":0..1}}, a share of the screen). One row per church + login + key.
 */
@Data
@Entity
@Table(name = "user_ui_preference",
       uniqueConstraints = @UniqueConstraint(name = "uq_user_ui_preference", columnNames = { "client_id", "user_ref", "pref_key" }))
public class UserUiPreference {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "client_id", nullable = false, length = 100)
    private String clientId;

    /** The login inside the church: {@code user:<username>}, {@code church:<id>} or {@code member:<id>}. */
    @Column(name = "user_ref", nullable = false, length = 200)
    private String userRef;

    @Column(name = "pref_key", nullable = false, length = 50)
    private String prefKey;

    /** Small JSON value, written only by {@code UiPreferenceController} after validation. */
    @Column(name = "pref_value", nullable = false, length = 500)
    private String prefValue;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
