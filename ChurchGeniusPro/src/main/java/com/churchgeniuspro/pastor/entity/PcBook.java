package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/** A book in one login's personal research library (catalogue only). Private to that login. */
@Data
@Entity
@Table(name = "pc_book", indexes = @Index(name = "ix_pc_book_owner", columnList = "app_client_id, owner_login_id"))
public class PcBook {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "owner_login_id", nullable = false, updatable = false) private Long ownerLoginId;
    @Column(name = "title", nullable = false, length = 300) private String title;
    @Column(name = "author", length = 200) private String author;
    @Column(name = "publisher", length = 200) private String publisher;
    @Column(name = "isbn", length = 20) private String isbn;
    @Column(name = "category", length = 100) private String category;
    @Column(name = "link", length = 500) private String link;
    @Column(name = "notes", columnDefinition = "TEXT") private String notes;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at") private LocalDateTime updatedAt;
    @Column(name = "deleted_at") private LocalDateTime deletedAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); if (updatedAt == null) updatedAt = createdAt; }
}
