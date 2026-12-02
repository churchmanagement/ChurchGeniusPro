package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** A saved copy of a sermon (title, fields, sections) for version history and restore. */
@Data
@Entity
@Table(name = "pc_sermon_version", indexes = {
        @Index(name = "ix_pc_version_sermon", columnList = "app_client_id, sermon_id, version_no")
})
public class PcSermonVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "sermon_id", nullable = false, updatable = false)
    private Long sermonId;

    @Column(name = "version_no", nullable = false)
    private Integer versionNo;

    @Column(name = "snapshot_json", nullable = false, columnDefinition = "TEXT")
    private String snapshotJson;

    /** AUTOSAVE, MANUAL, AI_INSERT or RESTORE. */
    @Column(name = "reason", nullable = false, length = 12)
    private String reason;

    @Column(name = "created_by", length = 200)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
