package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.util.PasswordUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Logins closed by their own user — "Delete my account" in the Member Portal and
 * "Delete my login" on Account &amp; Privacy — listed for the Service Admin, who can
 * restore one (user decision 2026-12-03: soft delete, kept until the Service Admin decides).
 *
 * <p>A restore re-opens exactly the login that was closed: the original username and
 * member / staff reference go back on the {@code signup} row, the staff record is switched
 * on again with its e-mail, and a member's name returns to the chat messages they sent.
 * The password is NOT restored (it was erased when the login was closed): the row gets an
 * unusable random hash and the person sets a new password with Forgot Password.
 *
 * <p>Refused, with nothing changed, when the username or the person's reference is in use
 * by a newer live login, when the member / staff record is gone, or when another active
 * staff login already holds the same e-mail and role in that church.
 *
 * <p>Only rows that carry {@code deleted_username} are listed — logins closed before this
 * change, and logins removed by the church, did not keep it and cannot be restored here.
 */
@Service
public class DeletedAccountService {

    private static final Logger log = LoggerFactory.getLogger(DeletedAccountService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final String KIND_MEMBER = "MEMBER";
    public static final String KIND_STAFF  = "STAFF";

    private final LoginRepository logins;
    private final JdbcTemplate jdbc;
    private final EmailService email;

    public DeletedAccountService(LoginRepository logins, JdbcTemplate jdbc, EmailService email) {
        this.logins = logins; this.jdbc = jdbc; this.email = email;
    }

    public record Outcome(boolean ok, int status, String error, String message, String email, String name, String church) {
        static Outcome fail(int status, String error) { return new Outcome(false, status, error, null, null, null, null); }
    }

    /** The reference the login had before it was closed ("MBR…#deleted-12" → "MBR…"). */
    static String originalRef(String clientId) {
        if (clientId == null) return null;
        int i = clientId.indexOf("#deleted-");
        return i < 0 ? clientId : clientId.substring(0, i);
    }

    /** Closed logins that can be restored, newest first. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, client_id, deleted_username, deleted_at, deleted_kind, deleted_email FROM signup "
                        + "WHERE deleted = true AND deleted_username IS NOT NULL ORDER BY deleted_at DESC NULLS LAST, id DESC");
        for (Map<String, Object> r : rows) {
            String ref = originalRef((String) r.get("client_id"));
            String kind = (String) r.get("deleted_kind");
            Map<String, Object> who = person(kind, ref);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("kind", kind);
            m.put("username", r.get("deleted_username"));
            m.put("deletedAt", r.get("deleted_at") == null ? null : r.get("deleted_at").toString());
            m.put("name", who.getOrDefault("name", ""));
            m.put("role", who.getOrDefault("role", ""));
            m.put("email", KIND_STAFF.equals(kind) ? r.get("deleted_email") : who.getOrDefault("email", ""));
            m.put("churchClientId", who.getOrDefault("church", ""));
            m.put("churchName", churchName((String) who.get("church")));
            m.put("recordFound", !who.isEmpty());
            out.add(m);
        }
        return out;
    }

    /** name / role / email / church of the member or staff record behind a reference; empty when it is gone. */
    private Map<String, Object> person(String kind, String ref) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (ref == null || ref.isBlank()) return m;
        List<Map<String, Object>> rows = KIND_STAFF.equals(kind)
                ? jdbc.queryForList("SELECT id, first_name, last_name, role, client_id AS church, email FROM app_user WHERE user_id = ?", ref)
                : jdbc.queryForList("SELECT id, first_name, last_name, role, app_client_id AS church, email FROM family_member "
                        + "WHERE member_ref = ? AND delete_flag = false", ref);
        if (rows.isEmpty()) return m;
        Map<String, Object> r = rows.get(0);
        m.put("recordId", r.get("id"));
        m.put("name", (str(r.get("first_name")) + " " + str(r.get("last_name"))).trim());
        m.put("role", KIND_STAFF.equals(kind) ? str(r.get("role")) : "Member");
        m.put("email", str(r.get("email")));
        m.put("church", str(r.get("church")));
        return m;
    }

    private String churchName(String clientId) {
        if (clientId == null || clientId.isBlank()) return "";
        List<String> n = jdbc.queryForList("SELECT church_name FROM service_client WHERE client_id = ?", String.class, clientId);
        return n.isEmpty() || n.get(0) == null ? "" : n.get(0);
    }

    /**
     * Re-opens a closed login. One transaction: either everything is back or nothing changed.
     *
     * @param actor who did it, for the log ("service-admin:name")
     */
    @Transactional
    public Outcome restore(Integer signupId, String actor) {
        SignUp login = signupId == null ? null : logins.findById(signupId).orElse(null);
        if (login == null || !Boolean.TRUE.equals(login.getDeleted()) || login.getDeletedUsername() == null) {
            return Outcome.fail(404, "This login is not a closed account that can be restored.");
        }
        String username = login.getDeletedUsername();
        String ref = originalRef(login.getClientId());
        String kind = login.getDeletedKind();

        if (logins.findActiveByUsername(username).isPresent()) {
            return Outcome.fail(409, "The username “" + username + "” is now used by another login, so this one cannot be restored.");
        }
        if (ref == null || logins.findByClientId(ref).isPresent()) {
            return Outcome.fail(409, "This person already has a newer active login, so the old one cannot be restored.");
        }
        Map<String, Object> who = person(kind, ref);
        if (who.isEmpty()) {
            return Outcome.fail(409, KIND_STAFF.equals(kind)
                    ? "The staff record for this login no longer exists."
                    : "The member record for this login no longer exists in the church's families.");
        }
        Number recordId = (Number) who.get("recordId");
        String church = (String) who.get("church");
        String name = (String) who.get("name");
        String toEmail;

        if (KIND_STAFF.equals(kind)) {
            toEmail = login.getDeletedEmail();
            if (toEmail == null || toEmail.isBlank()) {
                return Outcome.fail(409, "The e-mail address of this staff login was not kept, so it cannot be restored.");
            }
            Integer clash = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM app_user WHERE client_id = ? AND LOWER(email) = LOWER(?) AND LOWER(role) = LOWER(?) "
                            + "AND id <> ?", Integer.class, church, toEmail, who.get("role"), recordId);
            if (clash != null && clash > 0) {
                return Outcome.fail(409, "Another staff login in this church already uses " + toEmail
                        + " with the same role, so this one cannot be restored.");
            }
            jdbc.update("UPDATE app_user SET delete_flag = false, enabled = true, email = ? WHERE id = ?", toEmail, recordId);
        } else {
            toEmail = (String) who.get("email");
            jdbc.update("UPDATE family_member SET portal_account_deleted_at = NULL WHERE id = ?", recordId);
            // Their name returns to the messages they sent.
            jdbc.update("UPDATE member_message SET sender_name = ? WHERE sender_member_id = ? AND sender_name = ?",
                    name.isBlank() ? "Member" : name, recordId, MemberAccountDeletionService.FORMER_MEMBER);
        }

        login.setUsername(username);
        login.setClientId(ref);
        login.setDeleted(false);
        login.setActive(true);
        // The old password was erased when the login was closed. Store a hash nobody knows;
        // the person sets a new password with Forgot Password.
        byte[] rnd = new byte[32];
        RANDOM.nextBytes(rnd);
        login.setPassword(PasswordUtil.encode(Base64.getUrlEncoder().withoutPadding().encodeToString(rnd)));
        login.markCredentialChanged();
        login.setDeletedUsername(null);
        login.setDeletedAt(null);
        login.setDeletedKind(null);
        login.setDeletedEmail(null);
        login.setUpdated(new Date());
        logins.save(login);

        log.info("AUDIT closed login restored: signup id={} kind={} church={} by={}", login.getId(), kind, church, actor);
        return new Outcome(true, 200, null,
                "Restored. " + (name.isBlank() ? "The person" : name) + " can sign in as “" + username
                        + "” after setting a new password with Forgot Password.",
                toEmail, name, church);
    }

    /** Tells the person their login is back. Account mail; failures only logged. */
    public void sendRestoredNotice(String toEmail, String name, String username, String appClientId) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            String safe = name == null ? "" : name.replace("<", "&lt;").replace(">", "&gt;");
            String safeUser = username == null ? "" : username.replace("<", "&lt;").replace(">", "&gt;");
            String html = "<p>Hello " + safe + ",</p>"
                    + "<p>Your ChurchGeniusPro login has been restored. Your username is <b>" + safeUser + "</b>.</p>"
                    + "<p>Your old password no longer works. On the sign-in page choose <b>Forgot Password?</b> "
                    + "to set a new one.</p>"
                    + "<p>If you did not ask for this, contact your church or support@churchgeniuspro.com.</p>";
            email.sendAccountEmail(toEmail, "Your ChurchGeniusPro login has been restored", html, appClientId);
        } catch (Exception e) {
            log.warn("Login-restored email failed for {}: {}", appClientId, e.getClass().getSimpleName());
        }
    }

    private static String str(Object o) { return o == null ? "" : o.toString(); }
}
