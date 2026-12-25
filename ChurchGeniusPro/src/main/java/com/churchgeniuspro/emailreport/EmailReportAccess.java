package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.outreach.OutreachAccess;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import com.churchgeniuspro.workflow.OwnerRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Which report sections a staff login may receive (2026-12-25).
 *
 * <p>One rule for the settings page and for the overnight job: a section is allowed when
 * the login could open its page right now. The answer comes from
 * {@link AiAccessPolicy#navAccess} — the map the side menu is built from — so an email can
 * never show more than the screen. For a stored login the same sign-in is built in memory
 * ({@link OwnerRequest}) from the saved permissions, read fresh each time.
 *
 * <p>Never eligible: the church owner login, Member Portal, Kids Portal, temporary-access,
 * NTAG and API-token sessions, a disabled or deleted login, and any login of a church whose
 * account is not active.
 */
@Service
public class EmailReportAccess {

    private static final Logger log = LoggerFactory.getLogger(EmailReportAccess.class);

    /** What one login may receive. Empty lists = nothing. */
    public record Eligibility(boolean staff, List<ReportSection> sections, String reason) {
        public static Eligibility none(boolean staff, String reason) { return new Eligibility(staff, List.of(), reason); }
        public List<ReportSection> of(Part part) {
            List<ReportSection> out = new ArrayList<>();
            for (ReportSection s : sections) if (s.part() == part) out.add(s);
            return out;
        }
        public boolean has(Part part) { return !of(part).isEmpty(); }
        public boolean any() { return !sections.isEmpty(); }
    }

    private final AiAccessPolicy policy;
    private final SubscriptionService subscriptions;
    private final UserPermissionsRepository permissions;
    private final LoginRepository logins;

    public EmailReportAccess(AiAccessPolicy policy, SubscriptionService subscriptions,
                             UserPermissionsRepository permissions, LoginRepository logins) {
        this.policy = policy;
        this.subscriptions = subscriptions;
        this.permissions = permissions;
        this.logins = logins;
    }

    /** True for an ordinary staff sign-in: not the church login, a member, a child, a badge, an NTAG or a token. */
    public static boolean isStaffSession(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null || s.getAttribute("username") == null) return false;
        if (AiAccessPolicy.isTemporaryAccess(s) || s.getAttribute("ntagCredId") != null
                || Boolean.TRUE.equals(s.getAttribute("apiToken")) || RoleGuard.isKidsPortalSession(s)) return false;
        if (RoleGuard.isMemberPortalSession(s) || s.getAttribute("memberId") != null) return false;
        Object church = s.getAttribute("church");
        if (Boolean.TRUE.equals(church) || "true".equalsIgnoreCase(String.valueOf(church))) return false;
        Object role = s.getAttribute("role");
        return RolePermissionDefaults.isStaffRole(role == null ? null : role.toString())
                && s.getAttribute("appUserId") instanceof Integer
                && s.getAttribute("appClientId") instanceof String c && !c.isBlank();
    }

    /** The signed-in login's sections, from its live session. */
    public Eligibility forRequest(HttpServletRequest request) {
        if (!isStaffSession(request)) return Eligibility.none(false, "Email reports are for staff logins.");
        String clientId = String.valueOf(request.getSession(false).getAttribute("appClientId"));
        return sections(request, clientId);
    }

    /** A stored login's sections, for the overnight job. The login is expected to belong to {@code clientId}. */
    public Eligibility forUser(AppUser user, String clientId) {
        if (user == null || clientId == null || !clientId.equals(user.getClientId())) return Eligibility.none(false, "No such login.");
        if (user.isDeleteFlag() || !user.isEnabled()) return Eligibility.none(false, "The login is not active.");
        if (!RolePermissionDefaults.isStaffRole(user.getRole())) return Eligibility.none(false, "Email reports are for staff logins.");
        String saved = permissions.findByAppUserId(user.getId()).map(UserPermissions::getPermissions).orElse(user.getPrivileges());
        String privileges = RolePermissionDefaults.effective(user.getRole(), saved);
        String username = user.getUserId() == null ? null
                : logins.findByClientId(user.getUserId()).map(SignUp::getUsername).orElse(null);
        if (username == null || username.isBlank()) return Eligibility.none(true, "The login has no sign-in.");
        return sections(OwnerRequest.of(user, username, privileges), clientId);
    }

    private Eligibility sections(HttpServletRequest request, String clientId) {
        try {
            if (!subscriptions.isAccountActive(clientId)) return Eligibility.none(true, "The church account is not active.");
            Map<String, Boolean> nav = policy.navAccess(request, clientId);
            boolean outreach = OutreachAccess.clientId(request) != null;
            List<ReportSection> out = new ArrayList<>();
            boolean accounting = false;
            for (ReportSection s : ReportSection.values()) {
                if (s == ReportSection.OUTREACH_SPENDING) continue;
                boolean ok = s.page() == null ? outreach : Boolean.TRUE.equals(nav.get(s.page()));
                if (!ok) continue;
                out.add(s);
                if (s.part() == Part.ACCOUNTING) accounting = true;
            }
            if (accounting && outreach) out.add(ReportSection.OUTREACH_SPENDING);
            if (out.isEmpty()) return Eligibility.none(true, "Your login has no page that a report covers.");
            return new Eligibility(true, Collections.unmodifiableList(out), null);
        } catch (RuntimeException e) {
            // Unclear = nothing: a report must never be built on a guess.
            log.warn("Email report access could not be resolved ({})", e.getClass().getSimpleName());
            return Eligibility.none(true, "Access could not be checked.");
        }
    }
}
