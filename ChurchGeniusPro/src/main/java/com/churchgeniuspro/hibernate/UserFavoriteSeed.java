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
 * Records that a login has been offered its starter Favorites (2026-12-07), so the
 * offer is made once. Without it, someone who removed every favorite would get the
 * starter list back at the next sign-in. One row per login per church; new table,
 * nothing existing is changed.
 */
@Data
@Entity
@Table(name = "user_favorite_seed",
       uniqueConstraints = @UniqueConstraint(name = "uq_user_favorite_seed", columnNames = { "client_id", "user_ref" }))
public class UserFavoriteSeed {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "client_id", nullable = false)
    private String clientId;

    /** The same per-login key {@code user_favorite.user_ref} uses. */
    @Column(name = "user_ref", nullable = false)
    private String userRef;

    @Column(name = "seeded_at", nullable = false)
    private LocalDateTime seededAt;

    /** How many favorites were added (0 when the login already had some). */
    @Column(name = "added")
    private Integer added;
}
