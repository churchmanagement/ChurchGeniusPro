package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * One line of a church's "which account does this go to" mapping for an accounting
 * export (2026-12-07): a fund (income), a purpose (expense) or the bank account, and
 * the account name it has in the other accounting program.
 *
 * <p>Only what the church typed. A fund or purpose with no row exports under its own
 * name, so the table starts empty and nothing has to be set up before the first
 * export. No existing table is changed by this feature.
 */
@Data
@Entity
@Table(name = "accounting_export_map",
       uniqueConstraints = @UniqueConstraint(name = "uq_acct_export_map",
               columnNames = {"app_client_id", "target", "kind", "source_id"}))
public class AccountingExportMap {

    public static final String KIND_INCOME = "INCOME";     // source_id = sub_source.id (fund)
    public static final String KIND_EXPENSE = "EXPENSE";   // source_id = purpose.id
    public static final String KIND_BANK = "BANK";         // source_id = 0

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "app_client_id", nullable = false, length = 100)
    private String appClientId;

    /** The export format this mapping is for, e.g. {@code QBO}. A later format keeps its own names. */
    @Column(name = "target", nullable = false, length = 20)
    private String target;

    @Column(name = "kind", nullable = false, length = 10)
    private String kind;

    @Column(name = "source_id", nullable = false)
    private Integer sourceId;

    @Column(name = "account_name", nullable = false, length = 200)
    private String accountName;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "updated_by", length = 150)
    private String updatedBy;
}
