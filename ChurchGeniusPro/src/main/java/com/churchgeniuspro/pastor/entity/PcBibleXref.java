package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/** A cross-reference from the OpenBible.info data (CC-BY; credited in the app). Shared reference data. */
@Data
@Entity
@Table(name = "pc_bible_xref", indexes = @Index(name = "ix_pc_xref_from", columnList = "from_book, from_chapter, from_verse"))
public class PcBibleXref {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "from_book", nullable = false)    private Integer fromBook;
    @Column(name = "from_chapter", nullable = false) private Integer fromChapter;
    @Column(name = "from_verse", nullable = false)   private Integer fromVerse;
    @Column(name = "to_book", nullable = false)      private Integer toBook;
    @Column(name = "to_chapter", nullable = false)   private Integer toChapter;
    @Column(name = "to_verse_from", nullable = false) private Integer toVerseFrom;
    @Column(name = "to_verse_to", nullable = false)  private Integer toVerseTo;
    @Column(name = "votes", nullable = false)        private Integer votes;
}
