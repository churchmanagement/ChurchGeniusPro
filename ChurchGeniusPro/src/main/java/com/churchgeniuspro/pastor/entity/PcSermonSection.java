package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

/**
 * One section of a sermon (introduction, point, sub-point, illustration …). Sections are ordered by
 * {@code sort_order}; a sub-point points at its point through {@code parent_id}. {@code body_html}
 * is sanitised on the server before it is stored; {@code body_text} is the plain text used for search.
 * A NOTES section is the author's private notes and is never shown to anyone else, even when the
 * sermon is shared.
 */
@Data
@Entity
@Table(name = "pc_sermon_section", indexes = {
        @Index(name = "ix_pc_section_sermon", columnList = "app_client_id, sermon_id, sort_order")
})
public class PcSermonSection {

    public static final java.util.List<String> KINDS = java.util.List.of(
            "INTRODUCTION", "POINT", "SUBPOINT", "ILLUSTRATION", "EXPLANATION", "APPLICATION",
            "CONCLUSION", "PRAYER", "DISCUSSION", "NOTES");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "sermon_id", nullable = false, updatable = false)
    private Long sermonId;

    @Column(name = "kind", nullable = false, length = 20)
    private String kind;

    @Column(name = "parent_id")
    private Long parentId;

    @ColumnDefault("0")
    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "title", length = 300)
    private String title;

    @Column(name = "body_html", columnDefinition = "TEXT")
    private String bodyHtml;

    @Column(name = "body_text", columnDefinition = "TEXT")
    private String bodyText;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (updatedAt == null) updatedAt = createdAt;
    }
}
