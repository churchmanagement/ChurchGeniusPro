package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/** The text of one page of an uploaded document (for citations "document, page N"). */
@Data
@Entity
@Table(name = "pc_doc_page", indexes = @Index(name = "ix_pc_doc_page_doc", columnList = "app_client_id, document_id, page_no"))
public class PcDocPage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100) private String appClientId;
    @Column(name = "document_id", nullable = false, updatable = false) private Long documentId;
    @Column(name = "page_no", nullable = false) private Integer pageNo;
    @Column(name = "text", columnDefinition = "TEXT") private String text;
}
