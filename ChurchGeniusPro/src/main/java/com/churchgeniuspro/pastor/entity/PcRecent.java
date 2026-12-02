package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** "Recently accessed sermons" for one login (the newest 20 are kept). */
@Data
@Entity
@Table(name = "pc_recent",
       uniqueConstraints = @UniqueConstraint(name = "uq_pc_recent", columnNames = {"app_client_id", "owner_login_id", "sermon_id"}),
       indexes = @Index(name = "ix_pc_recent_owner", columnList = "app_client_id, owner_login_id, viewed_at"))
public class PcRecent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "owner_login_id", nullable = false, updatable = false)
    private Long ownerLoginId;

    @Column(name = "sermon_id", nullable = false)
    private Long sermonId;

    @Column(name = "viewed_at", nullable = false)
    private LocalDateTime viewedAt;
}
