package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/** The pastor's own spoken words (the transcript), kept beside any AI-organised version. Private to the login. */
@Data
@Entity
@Table(name = "pc_voice_capture", indexes = @Index(name = "ix_pc_voice_owner", columnList = "app_client_id, owner_login_id, created_at"))
public class PcVoiceCapture {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "owner_login_id", nullable = false, updatable = false) private Long ownerLoginId;
    @Column(name = "sermon_id") private Long sermonId;
    @Column(name = "transcript", nullable = false, columnDefinition = "TEXT") private String transcript;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
