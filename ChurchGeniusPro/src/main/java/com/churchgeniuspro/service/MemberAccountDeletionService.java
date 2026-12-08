package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.MemberMessage;
import com.churchgeniuspro.hibernate.PushSubscription;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.DashboardPreferenceRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.MemberBlockRepository;
import com.churchgeniuspro.repository.MemberMessageRepository;
import com.churchgeniuspro.repository.MemberPreferenceRepository;
import com.churchgeniuspro.repository.PushSubscriptionRepository;
import com.churchgeniuspro.repository.TrialTipStateRepository;
import com.churchgeniuspro.repository.UserFavoriteRepository;
import com.churchgeniuspro.util.PasswordUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;

/**
 * Member self-service account deletion (mobile Phase 2, M4 — Apple 5.1.1(v) and the
 * Google Play account-deletion policy).
 *
 * <h3>What happens — the member's LOGIN is closed (soft delete, 2026-12-03)</h3>
 * <ul>
 *   <li>{@code signup}: marked deleted + inactive, password hash erased, username
 *       rewritten to {@code deleted-<id>-<hex>} (so the address can register again
 *       later), unlinked from any account link-group. The original username, the time
 *       and the kind are kept in {@code deleted_username / deleted_at / deleted_kind}
 *       so the Service Admin can restore the login ({@link DeletedAccountService}).</li>
 *   <li>Every remember-me credential (all devices) and every push subscription of the
 *       login ends. Member preferences, favourites, dashboard layout, trial-tip state
 *       and chat blocks are kept for a possible restore.</li>
 *   <li>Members Chat: messages they SENT keep their text in the other person's inbox
 *       but the sender name shows "Former member" until the login is restored.</li>
 * </ul>
 *
 * <h3>What is kept — the CHURCH's records</h3>
 * The {@code family_member} row and everything under it (giving, pledges, attendance,
 * statements, certificates) is the church's membership record, which it is required
 * to keep for its own accounting and tax statements. It is not deleted, not flagged,
 * and not anonymised; only {@code portal_account_deleted_at} is stamped so staff can
 * see the member no longer has a login. Removing the member from the roster remains
 * a staff action. The deletion page says exactly this.
 *
 * <p>Refused for Kids-portal (child), temporary-access and NTAG sessions, and for a
 * staff login that merely has a linked member: only a real Member session can delete
 * its own account.
 */
@Service
public class MemberAccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(MemberAccountDeletionService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    public static final String FORMER_MEMBER = "Former member";

    private final LoginRepository              logins;
    private final FamilyMemberRepository       members;
    private final MemberMessageRepository      messages;
    private final MemberBlockRepository        blocks;
    private final PushSubscriptionRepository   pushSubs;
    private final RememberMeService            rememberMe;
    private final MemberPreferenceRepository   memberPrefs;
    private final UserFavoriteRepository       favorites;
    private final DashboardPreferenceRepository dashboardPrefs;
    private final TrialTipStateRepository      tipState;
    private final PublicSubmissionNotificationService notifications;
    private final EmailService                 email;

    public MemberAccountDeletionService(LoginRepository logins, FamilyMemberRepository members,
                                        MemberMessageRepository messages, MemberBlockRepository blocks,
                                        PushSubscriptionRepository pushSubs, RememberMeService rememberMe,
                                        MemberPreferenceRepository memberPrefs, UserFavoriteRepository favorites,
                                        DashboardPreferenceRepository dashboardPrefs, TrialTipStateRepository tipState,
                                        PublicSubmissionNotificationService notifications, EmailService email) {
        this.logins = logins; this.members = members; this.messages = messages; this.blocks = blocks;
        this.pushSubs = pushSubs; this.rememberMe = rememberMe; this.memberPrefs = memberPrefs;
        this.favorites = favorites; this.dashboardPrefs = dashboardPrefs; this.tipState = tipState;
        this.notifications = notifications; this.email = email;
    }

    public record Outcome(boolean ok, int status, String error, String memberEmail, String memberName) {
        public static Outcome fail(int status, String error) { return new Outcome(false, status, error, null, null); }
    }

    /**
     * The church removes a member's Member Portal login from Accounts → Member Portal Users
     * (user decision 2026-11-19: "remove only the member's portal login").
     *
     * <p>Only the login goes: the sign-in row is closed exactly as in {@link #deleteOwnAccount}
     * (deleted + inactive, password erased, username and member reference released so the
     * person can register again later), remembered sign-ins and push subscriptions for it end.
     * The {@code family_member} row is NOT touched — the person stays in Families with their
     * giving, pledges, attendance, groups, messages and preferences exactly as they were.
     *
     * @return 404 when the member is not this church's or has no live portal login
     */
    @Transactional
    public Outcome removeLoginByChurch(Integer memberId, String appClientId) {
        if (memberId == null || appClientId == null || appClientId.isBlank()) return Outcome.fail(404, "Member not found.");
        FamilyMember member = members.findByIdAndTenant(memberId, appClientId).orElse(null);
        if (member == null) return Outcome.fail(404, "Member not found.");
        String memberRef = member.getMemberRef();
        SignUp login = memberRef == null || memberRef.isBlank() ? null
                : logins.findByClientId(memberRef).filter(s -> !Boolean.TRUE.equals(s.getDeleted())).orElse(null);
        if (login == null) return Outcome.fail(404, "This member has no Member Portal login.");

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
        for (PushSubscription ps : pushSubs.findByUserKeyAndActiveTrue(memberRef)) {
            ps.setActive(false);
            pushSubs.save(ps);
        }
        log.info("Member portal login removed by the church: signup id={} member id={} church={}", login.getId(), memberId, appClientId);
        return new Outcome(true, 200, null, member.getEmail(), MemberSafetyService.displayName(member));
    }

    /**
     * Deletes the login identified by {@code memberRef} (the session's clientId) after
     * checking {@code password}. {@code memberId} / {@code appClientId} come from the
     * session too; the family_member row must belong to that church.
     */
    @Transactional
    public Outcome deleteOwnAccount(String memberRef, Integer memberId, String appClientId,
                                    String username, String password) {
        if (memberRef == null || !memberRef.toUpperCase().startsWith("MBR") || memberId == null || appClientId == null) {
            return Outcome.fail(403, "Only a member account can be deleted here.");
        }
        SignUp login = logins.findByClientId(memberRef)
                .filter(s -> !Boolean.TRUE.equals(s.getDeleted()))
                .orElse(null);
        if (login == null) return Outcome.fail(404, "Account not found.");
        if (password == null || password.isBlank() || !PasswordUtil.matches(password, login.getPassword())) {
            return Outcome.fail(403, "The password you entered is not correct.");
        }
        FamilyMember member = members.findByIdAndTenant(memberId, appClientId).orElse(null);
        if (member == null) return Outcome.fail(404, "Member record not found.");

        Instant now = Instant.now();
        String memberEmail = member.getEmail();
        String memberName  = MemberSafetyService.displayName(member);

        // 1. The login itself. Closed, not erased (2026-12-03): the original username is kept
        //    so the Service Admin can restore the login; the password is still erased, so a
        //    restored login needs Forgot Password.
        login.setDeletedUsername(login.getUsername());
        login.setDeletedAt(now);
        login.setDeletedKind(DeletedAccountService.KIND_MEMBER);
        login.setDeleted(true);
        login.setActive(false);
        login.setPassword("");
        login.setUsername("deleted-" + login.getId() + "-" + hex(4));
        // Release the member reference (audit 2026-10-28, H2): the client-ID is the login's
        // key, and keeping it on the deleted row meant a later re-registration of the same
        // member inserted a second row with the same key (partial unique index in V23).
        login.setClientId(login.getClientId() + "#deleted-" + login.getId());
        login.setLinkGroup(null);
        login.setRemember(null);
        login.setUpdated(new Date());
        logins.save(login);

        // 2. Sign-ins end everywhere. Preferences, favourites, dashboard layout and chat
        //    blocks are KEPT (soft delete) so a restored login finds them again.
        rememberMe.revokeAllFor(login.getId());
        for (PushSubscription ps : pushSubs.findByUserKeyAndActiveTrue(memberRef)) {
            ps.setActive(false);
            pushSubs.save(ps);
        }

        // 3. Members Chat: while the login is closed their name does not show in other
        //    people's inboxes. A restore puts the name back (DeletedAccountService).
        List<MemberMessage> sent = messages.findSent(memberId);
        for (MemberMessage m : sent) {
            m.setSenderName(FORMER_MEMBER);
            messages.save(m);
        }

        // 4. The church's record is KEPT; stamp only.
        member.setPortalAccountDeletedAt(now);
        members.save(member);

        // 5. Tell the church (bell on /viewusers) — never blocks the deletion.
        notifications.record(appClientId, PublicSubmissionNotificationService.Type.ACCOUNT_DELETION,
                "Member portal account deleted",
                memberName + " closed their member portal login. Their membership record, giving history and "
                        + "statements are unchanged. ChurchGeniusPro support can restore the login if it is needed again.",
                member.getId() == null ? null : member.getId().longValue());

        log.info("Member account deleted: signup id={} member id={} church={}", login.getId(), memberId, appClientId);
        return new Outcome(true, 200, null, memberEmail, memberName);
    }

    /** Confirmation to the member. Account mail (never blocked for trial tenants); failures only logged. */
    public void sendConfirmation(String toEmail, String name, String appClientId) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            String safeName = name == null ? "" : name.replace("<", "&lt;").replace(">", "&gt;");
            String html = "<p>Hello " + safeName + ",</p>"
                    + "<p>Your Church Genius Pro member portal account has been deleted as you requested. "
                    + "You can no longer sign in with it. The closed login is kept on file; if you need it "
                    + "back, ask your church office or write to support@churchgeniuspro.com.</p>"
                    + "<p>Your church keeps its own membership and giving records, which it needs for its "
                    + "accounting and year-end statements. If you would also like to be removed from the "
                    + "church's records, please contact the church office directly.</p>"
                    + "<p>If you did not request this, contact your church immediately.</p>";
            email.sendAccountEmail(toEmail, "Your member portal account has been deleted", html, appClientId);
        } catch (Exception e) {
            log.warn("Account-deletion confirmation email failed for {}: {}", appClientId, e.getMessage());
        }
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
