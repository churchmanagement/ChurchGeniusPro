package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * A church's own (dedicated) texting number (2026-12-08). Assigned by the Service Admin
 * after the number has been bought and registered in the platform's Twilio account; the
 * church is billed for it outside the app. One number per church, one church per number.
 *
 * <p>A church with no row here sends from the shared platform number, exactly as before,
 * and has no text inbox. New table.
 */
@Data
@Entity
@Table(name = "church_sms_number")
public class ChurchSmsNumber {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, unique = true, length = 100)
    private String appClientId;

    /** E.164, e.g. +19135550142. */
    @Column(name = "phone_number", nullable = false, unique = true, length = 20)
    private String phoneNumber;

    @Column(name = "note", length = 300)
    private String note;

    @Column(name = "assigned_by", length = 150)
    private String assignedBy;

    @Column(name = "assigned_at", nullable = false)
    private LocalDateTime assignedAt;
}
