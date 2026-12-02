package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/** Sermon ↔ tag link. */
@Data
@Entity
@Table(name = "pc_sermon_tag",
       uniqueConstraints = @UniqueConstraint(name = "uq_pc_sermon_tag", columnNames = {"sermon_id", "tag_id"}),
       indexes = @Index(name = "ix_pc_sermon_tag_client", columnList = "app_client_id, tag_id"))
public class PcSermonTag {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "sermon_id", nullable = false)
    private Long sermonId;

    @Column(name = "tag_id", nullable = false)
    private Long tagId;
}
