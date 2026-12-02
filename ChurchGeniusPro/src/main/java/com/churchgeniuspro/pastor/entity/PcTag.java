package com.churchgeniuspro.pastor.entity;

import jakarta.persistence.*;
import lombok.Data;

/** A tag / category name, private to the login that created it. */
@Data
@Entity
@Table(name = "pc_tag",
       uniqueConstraints = @UniqueConstraint(name = "uq_pc_tag_owner_name", columnNames = {"app_client_id", "owner_login_id", "name"}))
public class PcTag {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_client_id", nullable = false, updatable = false, length = 100)
    private String appClientId;

    @Column(name = "owner_login_id", nullable = false, updatable = false)
    private Long ownerLoginId;

    @Column(name = "name", nullable = false, length = 80)
    private String name;
}
