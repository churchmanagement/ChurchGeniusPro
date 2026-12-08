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
 * A staff login that asked for the Monday care-list email (2026-12-08). The row is the
 * whole setting: present = send, absent = do not. The address and the permissions are
 * read from the login at send time, so a login that is removed, disabled or loses
 * Follow-Ups stops getting the email without anything here changing. New table.
 */
@Data
@Entity
@Table(name = "care_list_subscription",
       uniqueConstraints = @UniqueConstraint(name = "uq_care_list_subscription", columnNames = { "app_client_id", "app_user_id" }))
public class CareListSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** {@code app_user.id} of the login. */
    @Column(name = "app_user_id", nullable = false)
    private Integer appUserId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
