package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * A document the pastor uploaded (a legally owned PDF, Word file or text) for private questions and
 * answers. The file and its text are private to the login that uploaded it and never shared.
 */
@Data
@Entity
@Table(name = "pc_document", indexes = @Index(name = "ix_pc_document_owner", columnList = "app_client_id, owner_login_id"))
public class PcDocument {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "owner_login_id", nullable = false, updatable = false) private Long ownerLoginId;
    @Column(name = "title", nullable = false, length = 300) private String title;
    @Column(name = "file_name", length = 300) private String fileName;
    @Column(name = "content_type", length = 120) private String contentType;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "page_count") private Integer pageCount;
    @Column(name = "status", length = 20) private String status;
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "file_data", columnDefinition = "bytea") private byte[] fileData;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @Column(name = "deleted_at") private LocalDateTime deletedAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
