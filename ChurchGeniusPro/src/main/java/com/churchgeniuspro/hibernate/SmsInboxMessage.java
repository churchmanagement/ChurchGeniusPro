package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One text in a church's inbox (2026-12-08): a reply a person sent to the church's own
 * number ({@code IN}) or an answer a staff login sent from the inbox ({@code OUT}).
 * Broadcasts, reminders and keyword replies (STOP, YES, GIVE…) are not kept here.
 * Rows older than twelve months are deleted by {@code TextInboxRetentionScheduler}. New table.
 */
@Data
@Entity
@Table(name = "sms_inbox_message", indexes = {
        @Index(name = "idx_sms_inbox_client_phone", columnList = "app_client_id,phone_number,created_at"),
        @Index(name = "idx_sms_inbox_created", columnList = "created_at") })
public class SmsInboxMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** The person's number, E.164. */
    @Column(name = "phone_number", nullable = false, length = 20)
    private String phoneNumber;

    /** IN | OUT. */
    @Column(name = "direction", nullable = false, length = 3)
    private String direction;

    @Column(name = "body", nullable = false, length = 1600)
    private String body;

    /** Twilio's message id for an inbound text; a redelivered webhook is stored once. */
    @Column(name = "provider_sid", unique = true, length = 64)
    private String providerSid;

    /** The staff login that sent an OUT message. */
    @Column(name = "sent_by", length = 150)
    private String sentBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** When a staff login first opened the conversation after this IN message arrived. */
    @Column(name = "read_at")
    private LocalDateTime readAt;
}
