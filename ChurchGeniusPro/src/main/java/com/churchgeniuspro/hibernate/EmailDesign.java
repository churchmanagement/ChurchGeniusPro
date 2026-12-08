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
 * A saved email design from the Compose Email designer (2026-12-07): a name and the
 * list of blocks as JSON, owned by one church. Not a sent email and not a log; a
 * design is only what the church chose to keep for reuse. New table; nothing existing
 * is changed.
 */
@Data
@Entity
@Table(name = "email_design")
public class EmailDesign {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    /** The blocks, exactly as the designer sent them and as the renderer accepted them. */
    @Column(name = "design_json", nullable = false, columnDefinition = "TEXT")
    private String designJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;
}
