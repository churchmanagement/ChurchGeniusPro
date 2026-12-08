package com.churchgeniuspro.hibernate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.ToString;

import java.util.Date;

@Data
@ToString(exclude = {"password", "demoPassword", "remember"})   // never in a log line, even by accident (2026-10-28 logging audit)
@Entity
@Table(name = "signup")
public class SignUp {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "signup_seq")
    @SequenceGenerator(name = "signup_seq", sequenceName = "signup_id_seq", allocationSize = 1)
    @Column(name = "id", nullable = false, updatable = false)
    private Integer id;

    @Column(name = "client_id")
    private String clientId;

    @Column(name = "username", nullable = false, unique = true)
    private String username;

    @Column(name = "password", nullable = false)
    private String password;

    /**
     * Plaintext copy of the originally generated password, stored ONLY for
     * demo/test tenants so the Service Admin "Demo Tenant Credentials" table
     * can display the real, usable login password after a page reload (the
     * {@link #password} column holds only the one-way BCrypt hash). Always
     * {@code null} for real user accounts — never populated by the normal
     * signup/registration flows.
     */
    @Column(name = "demo_password")
    private String demoPassword;

    @Column(name = "active")
    private Boolean active;

    @Column(name = "deleted")
    private Boolean deleted;

    @Column(name = "church_id")
    private Integer churchId;

    @Column(name = "church")
    private Boolean church;

    @Column(name = "created", updatable = false)
    private Date created;

    @Column(name = "updated")
    private Date updated;

    @Column(name = "locked")
    private Boolean locked;

    @Column(name = "remember")
    private String remember;

    /**
     * Shared link-group UUID.  When this signup record belongs to a cross-type
     * account link (e.g. a member portal account linked with staff accounts), all
     * members of that link-group share the same non-null UUID here.
     * Set to {@code null} to remove from any link-group.
     */
    @Column(name = "link_group")
    private String linkGroup;

    /**
     * Credential version (2026-11-11, App Store security review): raised by one every time this login's password is
     * set. A session records the version it signed in with ({@code util.CredentialSessions}); AuthFilter and
     * /api/session refuse a session whose version no longer matches, so a password change or reset ends every
     * other open session on every browser, device and app instance. Existing rows start at 0.
     */
    @org.hibernate.annotations.ColumnDefault("0")
    @Column(name = "credential_version", nullable = false)
    private Integer credentialVersion = 0;

    /**
     * Soft delete of a login by its own user (2026-12-03, user decision): "Delete my account"
     * in the Member Portal and "Delete my login" on Account &amp; Privacy close the login but
     * keep it restorable by the Service Admin. These columns hold what a restore needs; they
     * are all {@code null} on a live login and on logins closed before this change (those
     * cannot be restored, their username was not kept).
     */
    @Column(name = "deleted_username")
    private String deletedUsername;

    /** When the user closed the login. */
    @Column(name = "deleted_at")
    private java.time.Instant deletedAt;

    /** {@code MEMBER} or {@code STAFF}. */
    @Column(name = "deleted_kind", length = 16)
    private String deletedKind;

    /** A staff login's e-mail at the time it was closed (the app_user row's address is released). */
    @Column(name = "deleted_email")
    private String deletedEmail;

    /** Call whenever the password is set to a new value (reset, claim, admin reset). */
    public void markCredentialChanged() {
        credentialVersion = (credentialVersion == null ? 0 : credentialVersion) + 1;
    }
}
