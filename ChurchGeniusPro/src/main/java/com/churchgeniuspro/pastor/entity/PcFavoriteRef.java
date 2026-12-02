package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/** A Bible reference one login saved as a favourite, with an optional note. Private to that login. */
@Data
@Entity
@Table(name = "pc_favorite_ref", indexes = @Index(name = "ix_pc_fav_ref_owner", columnList = "app_client_id, owner_login_id"))
public class PcFavoriteRef {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "owner_login_id", nullable = false, updatable = false) private Long ownerLoginId;
    @Column(name = "book_no", nullable = false) private Integer bookNo;
    @Column(name = "chapter", nullable = false) private Integer chapter;
    @Column(name = "verse_from") private Integer verseFrom;
    @Column(name = "verse_to") private Integer verseTo;
    @Column(name = "translation", length = 8) private String translation;
    @Column(name = "note", length = 1000) private String note;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    @PrePersist void onCreate() { if (createdAt == null) createdAt = LocalDateTime.now(); }
}
