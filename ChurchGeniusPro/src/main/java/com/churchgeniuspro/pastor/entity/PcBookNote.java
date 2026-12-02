package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/** A note on a page of a book in the personal library. */
@Data
@Entity
@Table(name = "pc_book_note", indexes = @Index(name = "ix_pc_book_note_book", columnList = "app_client_id, book_id"))
public class PcBookNote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "book_id", nullable = false, updatable = false) private Long bookId;
    @Column(name = "page", length = 40) private String page;
    @Column(name = "note", nullable = false, columnDefinition = "TEXT") private String note;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
