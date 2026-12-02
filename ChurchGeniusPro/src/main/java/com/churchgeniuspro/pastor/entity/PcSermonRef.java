package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/**
 * A Bible reference used in a sermon, stored as structured fields (book number 1–66, chapter,
 * verse range, translation) — never as free text, so references can be checked against the bundled
 * public-domain Bible text and searched exactly.
 */
@Data
@Entity
@Table(name = "pc_sermon_ref", indexes = {
        @Index(name = "ix_pc_ref_sermon", columnList = "app_client_id, sermon_id"),
        @Index(name = "ix_pc_ref_book", columnList = "app_client_id, book_no, chapter")
})
public class PcSermonRef {

    public static final String ROLE_MAIN = "MAIN";
    public static final String ROLE_SUPPORTING = "SUPPORTING";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "sermon_id", nullable = false, updatable = false)
    private Long sermonId;

    @Column(name = "section_id")
    private Long sectionId;

    @Column(name = "book_no", nullable = false)
    private Integer bookNo;

    @Column(name = "chapter", nullable = false)
    private Integer chapter;

    @Column(name = "verse_from")
    private Integer verseFrom;

    @Column(name = "verse_to")
    private Integer verseTo;

    /** KJV, WEB or ASV (public domain only — decision 3, 2026-12-02). */
    @Column(name = "translation", length = 8)
    private String translation;

    @Column(name = "ref_role", nullable = false, length = 12)
    private String refRole = ROLE_SUPPORTING;
}
