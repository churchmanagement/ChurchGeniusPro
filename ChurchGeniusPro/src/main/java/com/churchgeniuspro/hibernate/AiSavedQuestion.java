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
 * A question a login saved in the Genius Assistant to use again (2026-12-08), e.g.
 * "Record an income of $500 for Sunday offerings". Private to the login that saved it.
 * It is only text the person typed: retrieving it puts it back in the message box, where it
 * can be changed before it is submitted. New table.
 */
@Data
@Entity
@Table(name = "ai_saved_question", indexes = @Index(name = "idx_ai_saved_question_owner", columnList = "app_client_id,owner_key"))
public class AiSavedQuestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** The login: its username, or {@code m:<memberId>} for a Member Portal login without one. */
    @Column(name = "owner_key", nullable = false, length = 160)
    private String ownerKey;

    @Column(name = "question", nullable = false, length = 1000)
    private String question;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
