package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * A piece of text from a sermon section or an uploaded document, with its embedding (a float32
 * vector stored as bytes) for meaning search. Rebuilt whenever the source changes. Owned like its source.
 */
@Data
@Entity
@Table(name = "pc_chunk", indexes = {
        @Index(name = "ix_pc_chunk_owner", columnList = "app_client_id, owner_login_id, source_kind"),
        @Index(name = "ix_pc_chunk_source", columnList = "app_client_id, source_kind, source_id")
})
public class PcChunk {
    public static final String SERMON = "SERMON";
    public static final String DOCUMENT = "DOCUMENT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "owner_login_id", nullable = false, updatable = false) private Long ownerLoginId;
    @Column(name = "source_kind", nullable = false, length = 10) private String sourceKind;
    @Column(name = "source_id", nullable = false) private Long sourceId;
    @Column(name = "section_id") private Long sectionId;
    @Column(name = "section_kind", length = 20) private String sectionKind;
    @Column(name = "page_no") private Integer pageNo;
    @Column(name = "chunk_text", nullable = false, columnDefinition = "TEXT") private String chunkText;
    @Column(name = "embedding", columnDefinition = "bytea") private byte[] embedding;
    @Column(name = "model", length = 60) private String model;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
