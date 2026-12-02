package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/** A book from the personal library used for a sermon, with the pages used. */
@Data
@Entity
@Table(name = "pc_sermon_book",
       uniqueConstraints = @UniqueConstraint(name = "uq_pc_sermon_book", columnNames = {"sermon_id", "book_id"}),
       indexes = @Index(name = "ix_pc_sermon_book_client", columnList = "app_client_id, book_id"))
public class PcSermonBook {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "sermon_id", nullable = false) private Long sermonId;
    @Column(name = "book_id", nullable = false) private Long bookId;
    @Column(name = "pages", length = 200) private String pages;
}
