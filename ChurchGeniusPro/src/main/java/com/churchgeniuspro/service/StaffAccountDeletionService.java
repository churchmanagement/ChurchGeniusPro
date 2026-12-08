package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.PushSubscription;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AiConsentRepository;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.DashboardPreferenceRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.PersonalAccessTokenRepository;
import com.churchgeniuspro.repository.PushSubscriptionRepository;
import com.churchgeniuspro.repository.TrialTipStateRepository;
import com.churchgeniuspro.repository.UserFavoriteRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.util.PasswordUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.HexFormat;

/**
 * App Store readiness D7 — a staff login deletes ITSELF (Apple 5.1.1(v)).
 *
 * <h3>Closed (soft delete, 2026-12-03)</h3>
 * The {@code signup} login (password erased, username and client id released, every remembered
 * device revoked; original username and e-mail kept on the row for a Service Admin restore —
 * {@link DeletedAccountService}), the {@code app_user} staff record (marked deleted and disabled,
 * its e-mail released), personal access tokens (revoked) and push subscriptions. Saved
 * permissions, AI-consent answers, favourites, dashboard layout and alert settings are kept.
 *
 * <h3>Kept</h3>
 * Records the person entered for the church (gifts, expenses, follow-ups …) keep the name they
 * were saved with: the church's financial and ministry history must show who entered them. The
 * {@code app_user} row keeps first and last name for the same reason (some history views join it).
 *
 * <h3>Refused</h3>
 * Church logins (they request whole-church deletion instead), Member Portal / Kids Portal
 * sessions (they have their own path), temporary-access, NTAG and API-token sessions, and the
 * church's LAST active SuperAdmin — someone must still be able to run the church.
 */
@Service
public class StaffAccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(StaffAccountDeletionService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LoginRepository logins;
    private final AppUserRepository users;
    private final UserPermissionsRepository permissions;
    private final PersonalAccessTokenRepository tokens;
    private final PushSubscriptionRepository pushSubs;
    private final AiConsentRepository consents;
    private final UserFavoriteRepository favorites;
    private final DashboardPreferenceRepository dashboardPrefs;
    private final TrialTipStateRepository tipState;
    private final RememberMeService rememberMe;
    private final PublicSubmissionNotificationService notifications;
    private final EmailService email;
    private final JdbcTemplate jdbc;

    public StaffAccountDeletionService(LoginRepository logins, AppUserRepository users,
                                       UserPermissionsRepository permissions, PersonalAccessTokenRepository tokens,
                                       PushSubscriptionRepository pushSubs, AiConsentRepository consents,
                                       UserFavoriteRepository favorites, DashboardPreferenceRepository dashboardPrefs,
                                       TrialTipStateRepository tipState, RememberMeService rememberMe,
                                       PublicSubmissionNotificationService notifications, EmailService email,
                                       JdbcTemplate jdbc) {
        this.logins = logins; this.users = users; this.permissions = permissions; this.tokens = tokens;
        this.pushSubs = pushSubs; this.consents = consents; this.favorites = favorites;
        this.dashboardPrefs = dashboardPrefs; this.tipState = tipState; this.rememberMe = rememberMe;
        this.notifications = notifications; this.email = email; this.jdbc = jdbc;
    }

    /** 2026-11-09 — the login's own Income / Expense alert settings are removed with it (optional for older tests). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.repository.EntryAlertSettingRepository entryAlerts;

    public record Outcome(boolean ok, int status, String code, String error, String email, String name) {
        static Outcome fail(int status, String code, String error) { return new Outcome(false, status, code, error, null, null); }
    }

    /** True when another enabled, not-deleted SuperAdmin of the church exists. */
    boolean anotherSuperAdmin(String appClientId, Integer appUserId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM app_user WHERE client_id = ? AND id <> ? AND delete_flag = false "
                        + "AND enabled = true AND LOWER(role) = 'superadmin'",
                Integer.class, appClientId, appUserId);
        return n != null && n > 0;
    }

    /**
     * @param staffRef    the session's clientId (signup.client_id = app_user.user_id, "USR…")
     * @param appUserId   the session's app_user id
     * @param appClientId the session's church
     */
    @Transactional
    public Outcome deleteOwnLogin(String staffRef, Integer appUserId, String appClientId, String password) {
        if (staffRef == null || appUserId == null || appClientId == null || appClientId.isBlank()) {
            return Outcome.fail(403, "NOT_STAFF", "Only a staff login can be deleted here.");
        }
        AppUser user = users.findByIdAndClientId(appUserId, appClientId).filter(u -> !u.isDeleteFlag()).orElse(null);
        if (user == null || !staffRef.equals(user.getUserId())) {
            return Outcome.fail(404, "NOT_FOUND", "Account not found.");
        }
        SignUp login = logins.findByClientId(staffRef).filter(s -> !Boolean.TRUE.equals(s.getDeleted())).orElse(null);
        if (login == null) return Outcome.fail(404, "NOT_FOUND", "Account not found.");
        if (password == null || password.isBlank() || !PasswordUtil.matches(password, login.getPassword())) {
            return Outcome.fail(403, "BAD_PASSWORD", "The password you entered is not correct.");
        }
        if ("superadmin".equalsIgnoreCase(user.getRole()) && !anotherSuperAdmin(appClientId, appUserId)) {
            return Outcome.fail(409, "LAST_SUPERADMIN",
                    "You are the church's only SuperAdmin. Ask the church account to give another person the "
                            + "SuperAdmin role first, or request deletion of the whole church account.");
        }

        String toEmail = user.getEmail();
        String name = ((user.getFirstName() == null ? "" : user.getFirstName()) + " "
                + (user.getLastName() == null ? "" : user.getLastName())).trim();

        // 1. The login. Closed, not erased (2026-12-03): what a restore needs is kept on the row.
        login.setDeletedUsername(login.getUsername());
        login.setDeletedAt(java.time.Instant.now());
        login.setDeletedKind(DeletedAccountService.KIND_STAFF);
        login.setDeletedEmail(toEmail);
        login.setDeleted(true);
        login.setActive(false);
        login.setPassword("");
        login.setUsername("deleted-" + login.getId() + "-" + hex(4));
        login.setClientId(login.getClientId() + "#deleted-" + login.getId());
        login.setLinkGroup(null);
        login.setRemember(null);
        login.setUpdated(new Date());
        logins.save(login);
        rememberMe.revokeAllFor(login.getId());

        // 2. The staff record: off. Its e-mail is released (the address can be invited again);
        //    the original is on the login row for a restore. Phone, address and permissions stay.
        user.setDeleteFlag(true);
        user.setEnabled(false);
        user.setEmail("deleted-" + user.getId() + "@deleted.invalid");
        user.setInviteToken(null);
        users.save(user);

        // 3. Access ends: API tokens revoked (never restored), push notifications off.
        //    Permissions, AI data-sharing answers, favourites, dashboard layout and alert
        //    settings are KEPT (soft delete) so a restored login finds them again.
        tokens.findByAppClientIdAndAppUserIdOrderByCreatedAtDesc(appClientId, appUserId).forEach(t -> {
            if (t.getRevokedAt() == null) { t.setRevokedAt(LocalDateTime.now()); t.setRevokedBy("account-deleted"); tokens.save(t); }
        });
        for (PushSubscription ps : pushSubs.findByUserKeyAndActiveTrue(staffRef)) {
            ps.setActive(false);
            pushSubs.save(ps);
        }

        // 4. Tell the church owner (bell on /viewusers) — never blocks.
        notifications.record(appClientId, PublicSubmissionNotificationService.Type.ACCOUNT_DELETION,
                "Staff login deleted",
                (name.isBlank() ? "A staff member" : name) + " closed their own staff login (" + user.getRole()
                        + "). Records they entered keep their name. ChurchGeniusPro support can restore the login if it is needed again.",
                user.getId() == null ? null : user.getId().longValue());

        log.info("Staff login deleted by its owner: signup id={} app_user id={} church={}", login.getId(), appUserId, appClientId);
        return new Outcome(true, 200, null, null, toEmail, name);
    }

    /** Confirmation to the address the login had. Failures only logged. */
    public void sendConfirmation(String toEmail, String name, String appClientId) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            String safe = name == null ? "" : name.replace("<", "&lt;").replace(">", "&gt;");
            String html = "<p>Hello " + safe + ",</p>"
                    + "<p>Your Church Genius Pro staff login has been deleted as you requested. You can no longer "
                    + "sign in with it, and every device it was remembered on has been signed out. The closed login is "
                    + "kept on file; if you need it back, write to support@churchgeniuspro.com.</p>"
                    + "<p>Records you entered for your church (for example gifts or expenses) stay in the church's "
                    + "history with your name, because the church needs them for its accounts.</p>"
                    + "<p>If you did not request this, contact your church immediately.</p>";
            email.sendAccountEmail(toEmail, "Your Church Genius Pro staff login has been deleted", html, appClientId);
        } catch (Exception e) {
            log.warn("Staff-deletion confirmation email failed for {}: {}", appClientId, e.getClass().getSimpleName());
        }
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
