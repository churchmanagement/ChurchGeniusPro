package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.repository.AppUserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * Provides session-state endpoints for the frontend.
 *
 * <ul>
 *   <li>{@code GET  /api/session} — returns session attributes when the caller
 *       has a valid session; returns HTTP 401 otherwise.</li>
 *   <li>{@code POST /api/logout}  — invalidates the current session and returns
 *       HTTP 200.  Safe to call even when no session exists.</li>
 * </ul>
 *
 * <p>These endpoints are intentionally <em>excluded</em> from the
 * {@code AuthFilter} path-checks so they work regardless of session state.
 */
@RestController
public class SessionController {

    private final AppUserRepository appUserRepository;

    /** 2026-11-09: the Genius Assistant chat panel (ai-chat.js); false = the classic results box under the search bar. */
    @org.springframework.beans.factory.annotation.Value("${ai.chat.ui:true}")
    private boolean aiChatUi = true;

    /**
     * The plan, for the two flags below. Field-injected and null-checked so this
     * controller's existing construction sites (and their tests) are unchanged.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.service.SubscriptionService subscriptionService;

    /** Full logout (remember-me + push + audit); optional so lightweight tests can omit it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private LoginController loginController;

    /** Which side-menu pages this staff login may open (same rule as the page routes); optional for tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.service.AiAccessPolicy accessPolicy;

    /** Scheduled email reports (2026-12-25). Field-injected so the constructor and its callers are unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.emailreport.EmailReportSettingsService emailReports;

    /** Two-way texting (2026-12-08). Field-injected so the constructor and its callers are unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.churchgeniuspro.textinbox.TextInboxService textInboxService;

    public SessionController(AppUserRepository appUserRepository) {
        this.appUserRepository = appUserRepository;
    }

    /** Test seam — supply the plan without a Spring context. */
    public void setSubscriptionService(com.churchgeniuspro.service.SubscriptionService s) {
        this.subscriptionService = s;
    }

    // ── GET /api/session ──────────────────────────────────────────────────────

    /**
     * Returns the attributes stored in the current HTTP session.
     *
     * <p>HTTP 200 + body {@code {"authenticated":true, "clientId":…, …}} when a
     * valid session exists.
     * <p>HTTP 401 + body {@code {"authenticated":false}} when there is no
     * session or the session does not carry a {@code clientId} attribute (i.e.
     * the user has not logged in).
     */
    @GetMapping("/api/session")
    public ResponseEntity<Map<String, Object>> getSession(HttpServletRequest request) {

        HttpSession session = request.getSession(false);   // do NOT create a new session

        if (session == null || session.getAttribute("clientId") == null) {
            return ResponseEntity.status(401)
                    .body(Map.of("authenticated", false));
        }

        Map<String, Object> res = new HashMap<>();
        res.put("authenticated", true);
        // Temporary-access session flag — temp sessions own their sidebar via
        // temp-session.js, so session.js must NOT apply role/permission nav
        // filtering over it (which would hide the permitted pages).
        res.put("temporary", session.getAttribute("tempAccessId") != null);
        // NTAG restricted session flag — like temp sessions, the NTAG user's sidebar is
        // built from their exact permitted pages (ntag-session.js), so session.js must
        // NOT apply its role/permission nav filtering over it.
        res.put("ntag", session.getAttribute("ntagCredId") != null);
        res.put("clientId",   nvl(session.getAttribute("clientId")));
        res.put("username",   nvl(session.getAttribute("username")));
        res.put("church",     session.getAttribute("church"));          // Boolean
        res.put("churchId",   nvl(session.getAttribute("churchId")));
        res.put("appClientId",  session.getAttribute("appClientId"));  // String or null
        res.put("appUserId",    session.getAttribute("appUserId"));    // Integer or null
        // Re-read the saved map at most every 15 s (and give a never-saved Admin its role
        // defaults) so the menu built from this answer matches what the page guards enforce.
        com.churchgeniuspro.service.PermissionRefresher.refreshIfStale(session);
        res.put("privileges",   session.getAttribute("privileges"));   // JSON string or null
        res.put("subscription", nvl(session.getAttribute("subscription")));
        res.put("churchName", nvl(session.getAttribute("churchName")));

        // ── Self-heal: if firstName/lastName/role are missing from session,
        // look them up from app_user using clientId (for non-church staff accounts).
        String firstName = nvl(session.getAttribute("firstName"));
        String lastName  = nvl(session.getAttribute("lastName"));
        String role      = nvl(session.getAttribute("role"));

        boolean isChurch = Boolean.TRUE.equals(session.getAttribute("church"));
        if (!isChurch && firstName.isEmpty()) {
            String clientId = nvl(session.getAttribute("clientId"));
            if (!clientId.isEmpty()) {
                AppUser appUser = appUserRepository
                        .findByUserIdAndDeleteFlagFalse(clientId)
                        .orElse(null);
                if (appUser != null) {
                    firstName = nvl(appUser.getFirstName());
                    lastName  = nvl(appUser.getLastName());
                    role      = nvl(appUser.getRole());
                    // Persist back into session so subsequent calls don't repeat the lookup
                    session.setAttribute("firstName", firstName);
                    session.setAttribute("lastName",  lastName);
                    session.setAttribute("role",      role);
                }
            }
        }

        // Two-way texting (2026-12-08): true only when this church has its own number AND this
        // login may use the inbox, so the side menu shows the link only where it works.
        boolean textInbox = false;
        try {
            String inboxClient = com.churchgeniuspro.textinbox.TextInboxAccess.clientId(request);
            textInbox = inboxClient != null && textInboxService != null && textInboxService.numberOf(inboxClient) != null;
        } catch (Exception ignored) { /* no inbox link */ }
        res.put("textInbox", textInbox);

        res.put("firstName",  firstName);
        res.put("lastName",   lastName);
        res.put("role",       role);
        res.put("memberRole",       nvl(session.getAttribute("memberRole")));       // FamilyMember role (e.g. Son, Daughter, Child)
        res.put("memberId",         session.getAttribute("memberId"));               // Integer or null
        res.put("memberPrivileges", session.getAttribute("memberPrivileges"));       // JSON string or null (Member portal only)
        // Whether the AI Search / Assistant may be shown at all for this session — the
        // server's own requireFeature verdict (Kids Portal never; Members opt-in; staff
        // unless switched off), so the search bar is not drawn on the client's guess.
        boolean aiAssistantAllowed = com.churchgeniuspro.util.RoleGuard.featureAllowed(request, com.churchgeniuspro.util.RoleGuard.PERM_AI_ASSISTANT);
        res.put("aiChatUi", aiChatUi);

        // ── Plan state, for pages that do not load session.js ─────────────────
        // The Member and Kids portals render their own sidebar and never load
        // session.js, so window.CGP_FEATURES was never populated there and every
        // feature read as enabled — which is why a trial's Member Portal still
        // offered Guess It. Carried on the session payload those pages already
        // fetch, rather than sending them to a second endpoint.
        //
        // evaluationAccount is the same predicate the feature overlay, the public
        // page rule and the Plaid environment use (SubscriptionService →
        // EvaluationTenant), so "is this a trial or demo account" has one answer
        // across the application.
        String planTenant = firstNonBlank(str(session.getAttribute("appClientId")),
                                          str(session.getAttribute("clientId")));
        boolean evaluation = false;
        Map<String, Boolean> features = java.util.Collections.emptyMap();
        if (subscriptionService != null && planTenant != null) {
            try {
                evaluation = subscriptionService.isEvaluationTenant(planTenant);
                features   = subscriptionService.featureMap(planTenant);
            } catch (Exception ignored) { /* fail open: nothing hidden on a lookup error */ }
        }
        res.put("evaluationAccount", evaluation);
        res.put("features",          features);
        // 2026-11-11 Genius Assistant by plan: the assistant itself needs AI Type (aiSearch — off on Free), and its
        // 🎤 Voice and 🗣 Converse controls need aiVoice / aiConverse (off on Standard; on for Pro and Trial).
        // Same values the plan filter enforces on /api/ai-search, /api/voice and /api/ai-assist, so the client
        // only draws what the server will answer. A lookup error leaves the map empty (fail open, as above).
        res.put("aiAssistant", aiAssistantAllowed && !Boolean.FALSE.equals(features.get("aiSearch")));
        res.put("aiVoice",     !Boolean.FALSE.equals(features.get("aiVoice")));
        res.put("aiConverse",  !Boolean.FALSE.equals(features.get("aiConverse")));

        // Side menu: page path → may this staff login open it (2026-11-06). Computed by the
        // server from the same rules the page routes apply, so the menu never offers a link
        // that answers Access Denied (e.g. Attendance for an Accountant). Empty for member,
        // church, Kids Portal, temporary and NTAG sessions. Never fails the session call.
        Map<String, Boolean> navAccess = java.util.Collections.emptyMap();
        if (accessPolicy != null) {
            try { navAccess = accessPolicy.navAccess(request, planTenant); }
            catch (Exception ignored) { /* menu falls back to the permission keys */ }
        }
        // Text inbox link (2026-12-08): listed for EVERY session, so it is hidden unless this church
        // has its own number and this login may use the inbox.
        navAccess = new java.util.LinkedHashMap<>(navAccess);
        navAccess.put("/textInbox", textInbox);
        // Outreach & Missions link (2026-12-13): the same rule its page route applies.
        boolean outreach = false;
        try { outreach = com.churchgeniuspro.outreach.OutreachAccess.clientId(request) != null; }
        catch (Exception ignored) { /* no link */ }
        navAccess.put("/outreach", outreach);
        // Email Reports link (2026-12-25): listed for EVERY session, so it is hidden unless this is
        // a staff sign-in of a church the Service Admin has switched reports on for.
        boolean reportsLink = false;
        try {
            reportsLink = emailReports != null
                    && com.churchgeniuspro.emailreport.EmailReportAccess.isStaffSession(request)
                    && emailReports.enabledFor(str(request.getSession(false).getAttribute("appClientId")));
        } catch (Exception ignored) { /* no link */ }
        navAccess.put("/emailReports", reportsLink);
        res.put("navAccess", navAccess);

        return ResponseEntity.ok(res);
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return (b != null && !b.isBlank()) ? b : null;
    }

    // ── POST /api/logout ──────────────────────────────────────────────────────

    /**
     * Invalidates the current HTTP session (if one exists) and returns a
     * success confirmation.  The frontend is responsible for redirecting to the
     * login page.
     */
    @PostMapping("/api/logout")
    public ResponseEntity<Map<String, Object>> logout(
            @org.springframework.web.bind.annotation.RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response) {

        // Phase 1 (M2/M3): this used to invalidate the session and nothing else, so a
        // page that signed out through here left the remember-me cookie — and the
        // device's push subscription — alive. It now does what /api/auth/logout does.
        if (loginController != null) {
            return loginController.logout(body, request, response);
        }
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.ok(Map.of("status", "success"));
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    /** Returns the attribute as a String, or an empty string when null. */
    private static String nvl(Object value) {
        return value != null ? value.toString() : "";
    }
}
