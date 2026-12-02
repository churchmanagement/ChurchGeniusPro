package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/**
 * One verse of a bundled public-domain Bible translation (KJV, WEB, ASV). Reference data shared by
 * every church — loaded from {@code classpath:pastor/bible/*.tsv.gz} by BibleTextLoader, never
 * edited, so it has no church column.
 */
@Data
@Entity
@Table(name = "pc_bible_verse",
       uniqueConstraints = @UniqueConstraint(name = "uq_pc_bible_verse", columnNames = {"translation", "book_no", "chapter", "verse"}))
public class PcBibleVerse {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "translation", nullable = false, length = 8)
    private String translation;

    @Column(name = "book_no", nullable = false)
    private Integer bookNo;

    @Column(name = "chapter", nullable = false)
    private Integer chapter;

    @Column(name = "verse", nullable = false)
    private Integer verse;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;
}
