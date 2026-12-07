package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.ChurchRegistration;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.repository.PushSubscriptionRepository;
import com.churchgeniuspro.service.EmailLoginResolver;
import com.churchgeniuspro.service.LoginProtectionService;
import com.churchgeniuspro.service.RememberMeService;
import com.churchgeniuspro.service.SecurityAuditService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.PasswordUtil;
import com.churchgeniuspro.util.KidsPortalEligibility;
import com.churchgeniuspro.util.RoleGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
public class LoginController {

    private static final Logger LOG = LoggerFactory.getLogger(LoginController.class);

    /**
     * The Capacitor shell appends this to the WebView's User-Agent
     * ({@code capacitor.config.ts} → {@code appendUserAgent}). Mobile Phase 3.
     */
    public static final String APP_UA_MARKER = "ChurchGeniusProApp/";
    public static final String KIDS_PORTAL_APP_MESSAGE =
            "The Kids Portal is available on the website, not in the app. Please sign in at churchgeniuspro.net.";

    /** True when the request comes from the Android / iOS shell. */
    public static boolean isAppShell(HttpServletRequest request) {
        String ua = request == null ? null : request.getHeader("User-Agent");
        return ua != null && ua.contains(APP_UA_MARKER);
    }

    /*
     * Remember-me (Phase 1, M2): the cookie, its hashing, rotation and revocation all
     * live in RememberMeService — one per-device row per browser instead of the old
     * single signup.remember column. This controller only decides WHEN to issue,
     * refresh or revoke.
     */

    /**
     * Dummy BCrypt hash of a value nobody will ever submit. When the username does not
     * exist we still verify the submitted password against this, so an unknown account
     * costs the same ~100ms of hashing as a known one. Without it, response time alone
     * reveals which usernames are real — enumeration by stopwatch.
     */
    private static final String DUMMY_HASH =
            "$2a$10$6pi7JA3CYLVakVOrebM9Be5p5xbHQ92y/gWS3Mr07agmZ4XkCWu0K";

    private final LoginRepository              loginRepository;
    private final AppUserRepository            appUserRepository;
    private final ChurchRegistrationRepository churchRegistrationRepository;
    private final ServiceClientRepository      serviceClientRepository;
    private final UserPermissionsRepository    userPermissionsRepository;
    private final FamilyMemberRepository       familyMemberRepository;
    private final LoginProtectionService       loginProtection;
    private final SecurityAuditService         securityAudit;
    private final com.churchgeniuspro.service.DemoAccessService demoAccess;
    private final RememberMeService            rememberMe;
    private final PushSubscriptionRepository   pushSubRepo;

    public LoginController(LoginRepository loginRepository,
                           AppUserRepository appUserRepository,
                           ChurchRegistrationRepository churchRegistrationRepository,
                           ServiceClientRepository serviceClientRepository,
                           UserPermissionsRepository userPermissionsRepository,
                           FamilyMemberRepository familyMemberRepository,
                           LoginProtectionService loginProtection,
                           SecurityAuditService securityAudit,
                           com.churchgeniuspro.service.DemoAccessService demoAccess,
                           RememberMeService rememberMe,
                           PushSubscriptionRepository pushSubRepo) {
        this.securityAudit                = securityAudit;
        this.demoAccess                   = demoAccess;
        this.rememberMe                   = rememberMe;
        this.pushSubRepo                  = pushSubRepo;
        this.loginRepository              = loginRepository;
        this.appUserRepository            = appUserRepository;
        this.churchRegistrationRepository = churchRegistrationRepository;
        this.serviceClientRepository      = serviceClientRepository;
        this.userPermissionsRepository    = userPermissionsRepository;
        this.familyMemberRepository       = familyMemberRepository;
        this.loginProtection              = loginProtection;
    }

    /** Serves the login page at the root URL (canonical). */
    @GetMapping("/")
    public String rootPage() {
        return "forward:/login.html";
    }

    /**
     * Public account-deletion information page (mobile Phase 2, M4). Google Play
     * requires a web link that explains how to delete the account; the page points at
     * the in-app flow and states what the church keeps.
     */
    @GetMapping("/account-deletion")
    public String accountDeletionPage() {
        return "forward:/accountDeletion.html";
    }

    /**
     * Redirects the legacy /login GET URL to the canonical root URL (/).
     * Keeps old bookmarks and direct links working.
     * NOTE: POST /login is still the login API endpoint and is unaffected.
     */
    @GetMapping("/login")
    public String loginRedirect() {
        return "redirect:/";
    }

    /**
     * Validates credentials and optionally sets a persistent remember-me cookie.
     *
     * <p>Request body: {@code { "username": "...", "password": "...", "rememberMe": true }}
     * <p>Success:      {@code { "status": "success", "clientId": "CGP-00001", ... }}
     * <p>Failure:      {@code { "status": "error", "message": "Invalid username or password." }}
     *                  with HTTP 401 — deliberately identical whether the username exists
     *                  or the password was wrong, so the endpoint cannot be used to
     *                  enumerate accounts.
     * <p>Throttled:    {@code { "status": "error", "blocked": true, "message": "..." }}
     *                  with HTTP 429 and a {@code Retry-After} header, once
     *                  {@link LoginProtectionService} has opened a temporary block. The
     *                  message never states the threshold or the attempts remaining.
     *
     * <p>All brute-force decisions are made by {@link LoginProtectionService}; this method
     * only reports what happened. See {@code LOGIN_SECURITY.md} for the policy.
     */
    @ResponseBody
    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, Object> body,
                                                      HttpServletRequest request,
                                                      HttpServletResponse response) {
        String  username   = body.get("username")   instanceof String s ? s.trim() : "";
        String  password   = body.get("password")   instanceof String s ? s       : "";
        boolean rememberMeFlag = Boolean.TRUE.equals(body.get("rememberMe"));

        Map<String, Object> res = new HashMap<>();

        // ── Brute-force gate ─────────────────────────────────────────────────
        // Runs before the account lookup so a throttled attacker learns nothing at
        // all — not even whether the username exists.
        LoginProtectionService.GuardResult guard = loginProtection.check(request, username);
        if (guard.blocked()) {
            loginProtection.recordBlockedAttempt(request, username, "/login");
            res.put("status",  "error");
            res.put("blocked", true);
            res.put("message", guard.message());
            return ResponseEntity.status(429)
                    .header("Retry-After", String.valueOf(guard.retryAfterSeconds()))
                    .body(res);
        }

        if (username.isBlank() || password.isBlank()) {
            // Still counted: a flood of empty submissions is an attack pattern too.
            // With a blank username only the IP-scoped counter can advance.
            loginProtection.applyProgressiveDelay(loginProtection.recordFailure(
                    request, username, LoginProtectionService.REASON_MISSING_FIELDS, null, "/login"));
            res.put("status",  "error");
            res.put("message", "Username and password are required.");
            return ResponseEntity.status(400).body(res);
        }

        SignUp user = loginRepository.findByUsernameAndDeletedFalse(username).orElse(null);

        // ── Sign in with email (2026-12-07) ─────────────────────────────────
        // Only when the value is NOT a username: an existing username always wins, so
        // every username sign-in takes exactly the path it always has.
        if (user == null && emailLogins != null && EmailLoginResolver.looksLikeEmail(username)) {
            return emailLogin(username, password, body, rememberMeFlag, request, response);
        }

        if (user == null) {
            // Burn the same BCrypt work a real account would, so the response time of a
            // non-existent username matches that of a real one.
            PasswordUtil.matches(password, DUMMY_HASH);
            // Server-side only — the client always gets the same generic message.
            LOG.warn("Login 401 — no active signup row found for username='{}'", LoginProtectionService.mask(username));   // typed value may be a password
            loginProtection.applyProgressiveDelay(loginProtection.recordFailure(
                    request, username, LoginProtectionService.REASON_UNKNOWN_USER, null, "/login"));
            res.put("status",  "error");
            res.put("message", LoginProtectionService.GENERIC_FAILURE_MESSAGE);
            return ResponseEntity.status(401).body(res);
        }
        // ── Password verification (BCrypt-aware) ─────────────────────────────
        // PasswordUtil.matches() handles both BCrypt hashes ($2a$...) and
        // legacy plaintext rows so existing accounts keep working during migration.
        if (!PasswordUtil.matches(password, user.getPassword())) {
            // NOTE: never log the submitted password or its length — the length alone
            // narrows a brute-force search and belongs nowhere near a log file.
            LOG.warn("Login 401 — password mismatch for username='{}'", LoginProtectionService.mask(username));
            loginProtection.applyProgressiveDelay(loginProtection.recordFailure(
                    request, username, LoginProtectionService.REASON_BAD_PASSWORD,
                    user.getClientId(), "/login"));
            res.put("status",  "error");
            res.put("message", LoginProtectionService.GENERIC_FAILURE_MESSAGE);
            return ResponseEntity.status(401).body(res);
        }
        // ── Transparent migration: re-hash plaintext passwords on first login ─
        // If the stored value is still plaintext (no BCrypt prefix), hash it now
        // so the database is progressively migrated without any downtime or bulk
        // script. The user never notices — they typed the correct password.
        if (!PasswordUtil.isBCrypt(user.getPassword())) {
            try {
                user.setPassword(PasswordUtil.encode(password));
                loginRepository.save(user);
                LOG.info("Migrated plaintext password to BCrypt for username='{}'", username);
            } catch (Exception ex) {
                LOG.warn("Could not migrate password for username='{}': {}", username, ex.getMessage());
            }
        }

        return finishLogin(user, username, body, rememberMeFlag, request, response, res);
    }

    /**
     * Everything a sign-in does once the password of {@code user}'s own login has been
     * verified: account-state checks, subscription and demo windows, the Kids Portal
     * rules, the session, the audit record and remember-me. Shared, unchanged, by the
     * username path, the email path and the "Which account?" choice, so no way in can
     * skip a check.
     *
     * @param username the login's username (used for the audit trail and the
     *                 subscription queries) — never the email that was typed
     */
    private ResponseEntity<Map<String, Object>> finishLogin(SignUp user, String username, Map<String, Object> body,
                                                            boolean rememberMeFlag, HttpServletRequest request,
                                                            HttpServletResponse response, Map<String, Object> res) {
        // ── Account-state checks ─────────────────────────────────────────────
        // Everything below this point runs only AFTER the correct password was supplied,
        // so these outcomes are recorded for audit but never counted towards the
        // brute-force thresholds: a member whose subscription lapsed must not be able to
        // throttle themselves out by retrying a password that is in fact correct. They
        // also cannot leak account existence, because reaching them requires the password.
        if (Boolean.FALSE.equals(user.getActive())) {
            loginProtection.recordDenied(request, username, "INACTIVE", user.getClientId(), "/login");
            res.put("status",  "error");
            res.put("message", "Your account is inactive. Please contact your administrator.");
            return ResponseEntity.status(403).body(res);
        }

        boolean isChurch  = Boolean.TRUE.equals(user.getChurch());
        // Member accounts (clientId starts with "MBR") have no AppUser row;
        // skip the subscription/active query that would always return 0 for them.
        String clientIdForCheck = user.getClientId() != null ? user.getClientId() : "";
        boolean isMemberAccount = clientIdForCheck.toUpperCase().startsWith("MBR");

        // The organisation whose subscription governs this login. For a church account the
        // signup's own clientId is the organisation; for a staff account it is the one on
        // their app_user row. Resolved here (rather than inside the branch below) so the
        // expiry check further down can use it.
        String orgClientId = isChurch ? clientIdForCheck : null;

        if (!isMemberAccount && !isChurch) {
            // For staff accounts (USR…): explicitly check app_user.enabled and delete_flag
            // before running the heavier subscription query, so the error message is clear.
            AppUser staffUser = appUserRepository.findByUserIdAndDeleteFlagFalse(clientIdForCheck).orElse(null);
            if (staffUser == null) {
                // No app_user row yet (invite not yet accepted) OR already hard-deleted.
                // Fall through to countValidNonChurchLogin which will also return 0.
            } else if (!staffUser.isEnabled()) {
                loginProtection.recordDenied(request, username, "STAFF_DISABLED", user.getClientId(), "/login");
                res.put("status",  "error");
                res.put("message", "Your account has been disabled. Please contact your administrator.");
                return ResponseEntity.status(403).body(res);
            } else if (staffUser.isDeleteFlag()) {
                loginProtection.recordDenied(request, username, "STAFF_DELETED", user.getClientId(), "/login");
                res.put("status",  "error");
                res.put("message", "Your account has been removed. Please contact your administrator.");
                return ResponseEntity.status(403).body(res);
            } else {
                orgClientId = staffUser.getClientId();
            }
        }

        // ── Demo/trial access window ─────────────────────────────────────────
        // Placed AFTER orgClientId is resolved, deliberately. signup.client_id holds
        // the app_user id for a staff login and the member ref for a portal login, so
        // only the resolved tenant reveals whether this is a demo account at all.
        // Enforced at authentication rather than in the UI, so an expired role cannot
        // reach the application by navigating straight to an internal URL.
        // Fails OPEN on infrastructure errors, matching this method's existing
        // contract (see lookupFailureFailsOpen): a database blip must not cost a
        // paying member their sign-in. A window we CAN read is still enforced.
        // Carried past the session rebuild below: the window is read here, but the
        // session it has to be recorded on does not exist until buildResponse().
        boolean             demoTrial         = false;
        java.time.LocalDate demoTrialEnd      = null;
        boolean             demoTrialAccepted = false;
        try {
            String demoTenant = orgClientId;
            if (demoTenant == null && isMemberAccount) {
                FamilyMember demoFm = familyMemberRepository.findByMemberRef(clientIdForCheck).orElse(null);
                if (demoFm != null) demoTenant = demoFm.getAppClientId();
            }
            if (demoAccess.isDemoClient(demoTenant)) {
                // ensureWindow, not a plain lookup: a demo login that pre-dates this
                // feature has no window, and "no window" must never mean "no limit".
                var demoWindow = demoAccess.ensureWindow(user.getId(), demoTenant, username);
                demoTrial         = true;
                demoTrialEnd      = demoWindow.getEndDate();
                demoTrialAccepted = demoWindow.isAgreementAccepted();
                if (!demoWindow.isUsable()) {
                    String why = demoWindow.getStatus();        // EXPIRED or BLOCKED
                    loginProtection.recordDenied(request, username, "DEMO_" + why, demoTenant, "/login");
                    LOG.warn("Login 403 — demo role {} for username='{}' tenant={}", why, username, demoTenant);
                    res.put("status",  "error");
                    res.put("message", "Your demo/trial access has expired. Please contact "
                                     + "support@churchgeniuspro.com if you have any questions "
                                     + "or would like to continue using the application.");
                    return ResponseEntity.status(403).body(res);
                }
            }
        } catch (Exception demoEx) {
            LOG.warn("Demo access check skipped for username='{}' — {}", username, demoEx.getMessage());
        }

        if (!isMemberAccount) {
            int validCount = isChurch
                    ? loginRepository.countValidChurchLogin(username)
                    : loginRepository.countValidNonChurchLogin(username);
            if (validCount == 0) {
                // "Account access is restricted" covers a dozen different causes and tells a
                // user nothing they can act on. When the cause is specifically a lapsed
                // subscription — which is the normal, expected end state for a trial or a
                // demo tenant — say so and give the date, so the person knows to renew
                // rather than filing a support ticket about a broken password. Safe to be
                // specific here: reaching this line already required the correct password.
                String expired = expiredSubscriptionMessage(orgClientId);
                loginProtection.recordDenied(request, username,
                        expired != null ? "SUBSCRIPTION_EXPIRED" : "ACCESS_RESTRICTED",
                        user.getClientId(), "/login");
                res.put("status",  "error");
                res.put("message", expired != null ? expired
                        : "Account access is restricted. Please contact your administrator.");
                return ResponseEntity.status(403).body(res);
            }
        } else {
            // ── Member / child portal accounts ─────────────────────────────────────
            // Neither query above applies to them: countValidNonChurchLogin joins through
            // app_user, and a portal login has no app_user row, so it would return 0 for
            // every member and the whole branch is skipped. The consequence was that a
            // member could keep signing in indefinitely after their church's subscription
            // had lapsed — the org was cut off but its members were not.
            //
            // Resolve the owning organisation through family_member and check that one
            // subscription. Deliberately fail-open: only a subscription we can positively
            // prove has expired blocks the sign-in, so a member whose linkage row is
            // missing or malformed is never newly locked out by this check.
            String memberOrg = resolveMemberOrgClientId(clientIdForCheck, user.getUsername());
            String expired   = expiredSubscriptionMessage(memberOrg);
            if (expired != null) {
                loginProtection.recordDenied(request, username, "SUBSCRIPTION_EXPIRED",
                        user.getClientId(), "/login");
                res.put("status",  "error");
                res.put("message", expired);
                return ResponseEntity.status(403).body(res);
            }
        }

        // ── Kids Portal 13+ rule (2026-11-04) ───────────────────────────────
        // Correct password, so a denial — never a failure count. Every stored sign-in
        // for this login is revoked so nothing stays remembered for an under-13.
        String ageBlock = ageRefusal(user);
        if (ageBlock != null) {
            loginProtection.recordDenied(request, username, "KIDS_PORTAL_AGE", user.getClientId(), "/login");
            forgetStoredSignIns(user, request, response);
            res.put("status",  "error");
            res.put("code",    KidsPortalEligibility.CODE);
            res.put("message", ageBlock);
            return ResponseEntity.status(403).body(res);
        }

        // ── Build session ──────────────────────────────────────────────────
        HttpSession existing = request.getSession(false);
        if (existing != null) existing.invalidate();
        HttpSession session = request.getSession(true);

        buildResponse(res, user, isChurch, session);

        com.churchgeniuspro.ai.consent.AppShellDetector.markSession(request, session);   // D6 sticky app flag

        // ── Mobile Phase 3 (M6 decision: adults-only app) ────────────────────
        // A Kids-portal (child) login is a web-only feature; the app shell refuses it
        // after the password check so the message is specific, and the half-built
        // session is discarded. Recorded as a denial, never a failure (correct password).
        if (isAppShell(request) && RoleGuard.isKidsPortalSession(session)) {
            session.invalidate();
            loginProtection.recordDenied(request, username, "KIDS_PORTAL_APP", user.getClientId(), "/login");
            return ResponseEntity.status(403).body(Map.of("status", "error", "message", KIDS_PORTAL_APP_MESSAGE));
        }

        // ── Demo/trial agreement gate ────────────────────────────────────────
        // Recorded on the session so DemoTrialAgreementFilter can enforce it without
        // a database read per request, and so the front end knows to raise the
        // acknowledgement popup. Only demo tenants get these attributes at all — a
        // regular account leaves this block with nothing set, and both the filter and
        // the client script are no-ops without them.
        if (demoTrial) {
            session.setAttribute("demoTrial",         Boolean.TRUE);
            session.setAttribute("demoTrialSignupId", user.getId());
            session.setAttribute("demoTrialEndDate",  demoTrialEnd == null ? "" : demoTrialEnd.toString());
            session.setAttribute("demoTrialAccepted", demoTrialAccepted);
            // Reported for API clients and the audit trail. The web UI does not read
            // these: demo-trial.js asks /api/demo/trial-agreement on every page load
            // instead, which is the safer design — the popup then reflects the row
            // rather than whatever the sign-in response said minutes ago.
            res.put("demoTrial",         true);
            res.put("demoTrialEndDate",  demoTrialEnd == null ? "" : demoTrialEnd.toString());
            res.put("demoTrialAccepted", demoTrialAccepted);
        }

        // ── Authentication succeeded — audit it ────────────────────────────
        // Runs AFTER buildResponse so the church name and role are on the session and can
        // go into the audit record. This also writes the SUCCESS row that resets this
        // account's failure counters (username+IP and username scopes); the IP-scoped
        // counter is deliberately left running — see LoginProtectionService.
        securityAudit.recordLogin(request, username, user.getClientId(), session);

        // ── Remember-me: one credential for THIS browser (Phase 1, M2) ────
        // Ticked: a new per-device row + cookie; every other remembered device of the
        // account keeps working. Unticked: only this browser's credential is revoked —
        // the old code cleared the single shared token and silently signed every other
        // device out.
        if (rememberMeFlag && isAppShell(request) && Boolean.TRUE.equals(body.get("deviceStore"))) {
            // Mobile Phase 6: the app keeps a device secret in the OS secure store behind
            // the biometric prompt and presents it to /api/auth/device-login. No cookie:
            // a remember cookie in the WebView would auto-login without the prompt.
            // `deviceStore` is sent only by an app build that ships the secure-storage and
            // biometric plugins on a device that can gate the secret; an older build (1.0)
            // or a phone without a lock screen gets the ordinary remember cookie below.
            String deviceName = body.get("deviceName") instanceof String d ? d : null;
            res.put("deviceToken", this.rememberMe.issueDeviceSecret(user, request, deviceName));
            this.rememberMe.revokeCurrent(request, response);
        } else if (rememberMeFlag) {
            this.rememberMe.issue(user, request, response);
        } else {
            this.rememberMe.revokeCurrent(request, response);
        }

        return ResponseEntity.ok(res);
    }

    // ── Sign in with email (2026-12-07) ──────────────────────────────────────

    /** Session attribute holding a pending "Which account?" choice (see {@link #emailLogin}). */
    static final String LOGIN_CHOICE_ATTR = "pendingLoginChoice";
    /** How long a pending choice stays usable. */
    static final long LOGIN_CHOICE_TTL_MS = 5 * 60 * 1000L;
    /** Password checks done for every email attempt, so 0, 1 and 2 linked logins take the same time. */
    private static final int MIN_EMAIL_HASH_CHECKS = 2;

    private EmailLoginResolver emailLogins;

    /** Setter-injected so the constructor (and every existing construction site) is unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEmailLogins(EmailLoginResolver emailLogins) { this.emailLogins = emailLogins; }

    /**
     * The typed value is an email address that is not a username. The password is
     * checked against the OWN password of every login linked to that address; only
     * logins it opens exist as far as the response is concerned.
     * <ul>
     *   <li>none → the same generic 401, counted and delayed exactly like a wrong
     *       username or password, so the form cannot be used to test email addresses;</li>
     *   <li>one → signed in through {@link #finishLogin}, as if its username was typed;</li>
     *   <li>several → {@code status: "choose"} with church name, role and username of
     *       each MATCHED login. Nothing is signed in yet; the choice is kept in the
     *       HTTP session (never sent to the browser) for a few minutes, single use.</li>
     * </ul>
     */
    private ResponseEntity<Map<String, Object>> emailLogin(String email, String password, Map<String, Object> body,
                                                           boolean rememberMeFlag, HttpServletRequest request,
                                                           HttpServletResponse response) {
        Map<String, Object> res = new HashMap<>();
        List<EmailLoginResolver.Candidate> candidates;
        try {
            candidates = emailLogins.resolve(email);
        } catch (Exception ex) {
            LOG.warn("Email sign-in lookup failed for '{}': {}", LoginProtectionService.mask(email), ex.getMessage());
            candidates = List.of();
        }
        List<EmailLoginResolver.Candidate> matched = new java.util.ArrayList<>();
        int checks = 0;
        for (EmailLoginResolver.Candidate c : candidates) {
            checks++;
            if (PasswordUtil.matches(password, c.login().getPassword())) matched.add(c);
        }
        for (; checks < MIN_EMAIL_HASH_CHECKS; checks++) PasswordUtil.matches(password, DUMMY_HASH);

        if (matched.isEmpty()) {
            LOG.warn("Login 401 — no login opened for email '{}'", LoginProtectionService.mask(email));
            loginProtection.applyProgressiveDelay(loginProtection.recordFailure(request, email,
                    candidates.isEmpty() ? LoginProtectionService.REASON_UNKNOWN_USER : LoginProtectionService.REASON_BAD_PASSWORD,
                    null, "/login"));
            res.put("status",  "error");
            res.put("message", LoginProtectionService.GENERIC_FAILURE_MESSAGE);
            return ResponseEntity.status(401).body(res);
        }

        if (matched.size() == 1) {
            SignUp user = matched.get(0).login();
            migratePlaintext(user, password);
            ResponseEntity<Map<String, Object>> out =
                    finishLogin(user, user.getUsername(), body, rememberMeFlag, request, response, res);
            if (out.getStatusCode().is2xxSuccessful()) {
                // The failures (if any) were counted against the typed email; a success clears them.
                loginProtection.recordSuccess(request, email, user.getClientId(), "/login");
            }
            return out;
        }

        // Several logins share this email AND this password: ask which one. The password has
        // been verified for each of them, so naming them reveals nothing to anyone else.
        for (EmailLoginResolver.Candidate c : matched) migratePlaintext(c.login(), password);
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        java.util.LinkedHashMap<String, Integer> byKey = new java.util.LinkedHashMap<>();
        java.util.HashMap<String, Integer> versions = new java.util.HashMap<>();
        List<Map<String, Object>> accounts = new java.util.ArrayList<>();
        for (EmailLoginResolver.Candidate c : matched) {
            byte[] raw = new byte[18];
            rnd.nextBytes(raw);
            String key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            byKey.put(key, c.login().getId());
            versions.put(key, c.login().getCredentialVersion() == null ? 0 : c.login().getCredentialVersion());
            Map<String, Object> a = new java.util.LinkedHashMap<>();
            a.put("key", key);
            a.put("churchName", c.churchName());
            a.put("role", c.role());
            a.put("username", c.login().getUsername());
            accounts.add(a);
        }
        java.util.HashMap<String, Object> choice = new java.util.HashMap<>();
        choice.put("expires", System.currentTimeMillis() + LOGIN_CHOICE_TTL_MS);
        choice.put("email", email);
        choice.put("logins", byKey);
        choice.put("versions", versions);
        choice.put("rememberMe", rememberMeFlag);
        choice.put("deviceStore", Boolean.TRUE.equals(body.get("deviceStore")));
        choice.put("deviceName", body.get("deviceName") instanceof String d ? d : null);
        request.getSession(true).setAttribute(LOGIN_CHOICE_ATTR, choice);

        res.put("status", "choose");
        res.put("accounts", accounts);
        return ResponseEntity.ok(res);
    }

    /** Same transparent BCrypt migration the username path does, for a login whose password just matched. */
    private void migratePlaintext(SignUp user, String password) {
        if (PasswordUtil.isBCrypt(user.getPassword())) return;
        try {
            user.setPassword(PasswordUtil.encode(password));
            loginRepository.save(user);
        } catch (Exception ex) {
            LOG.warn("Could not migrate password for username='{}': {}", user.getUsername(), ex.getMessage());
        }
    }

    /**
     * Completes an email sign-in after "Which account?": {@code { "key": "<one of the keys
     * /login returned>" }}. The key only selects among the logins whose password THIS
     * browser session already proved a moment ago; it is useless anywhere else, expires
     * after {@link #LOGIN_CHOICE_TTL_MS} and is consumed by the first attempt, right or
     * wrong. The chosen login then passes every check of {@link #finishLogin}.
     *
     * <p>Public like {@code /login} (whitelisted under {@code /api/auth}) and covered by
     * the same-origin filter on {@code /api/*}.
     */
    @ResponseBody
    @PostMapping("/api/auth/login-choice")
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> loginChoice(@RequestBody(required = false) Map<String, Object> body,
                                                            HttpServletRequest request,
                                                            HttpServletResponse response) {
        Map<String, Object> res = new HashMap<>();
        HttpSession pending = request.getSession(false);
        Object stored = pending == null ? null : pending.getAttribute(LOGIN_CHOICE_ATTR);
        if (pending != null) pending.removeAttribute(LOGIN_CHOICE_ATTR);          // single use, whatever happens next
        String key = body != null && body.get("key") instanceof String k ? k : "";

        Integer loginId = null;
        Map<String, Object> choice = stored instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
        if (choice != null && choice.get("expires") instanceof Long exp && exp >= System.currentTimeMillis()
                && choice.get("logins") instanceof Map<?, ?> logins && logins.get(key) instanceof Integer id) {
            loginId = id;
        }
        SignUp user = loginId == null ? null : loginRepository.findById(loginId).orElse(null);
        Object expectedVersion = choice != null && choice.get("versions") instanceof Map<?, ?> v ? v.get(key) : null;
        boolean usable = user != null && !Boolean.TRUE.equals(user.getDeleted())
                // A password change or reset since the check ends the choice, like it ends a session.
                && expectedVersion instanceof Integer ev
                && ev == (user.getCredentialVersion() == null ? 0 : user.getCredentialVersion());
        if (!usable) {
            res.put("status",  "error");
            res.put("expired", true);
            res.put("message", "That sign-in has expired. Please enter your email and password again.");
            return ResponseEntity.status(401).body(res);
        }

        LoginProtectionService.GuardResult guard = loginProtection.check(request, user.getUsername());
        if (guard.blocked()) {
            loginProtection.recordBlockedAttempt(request, user.getUsername(), "/login");
            res.put("status",  "error");
            res.put("blocked", true);
            res.put("message", guard.message());
            return ResponseEntity.status(429)
                    .header("Retry-After", String.valueOf(guard.retryAfterSeconds()))
                    .body(res);
        }

        Map<String, Object> carried = new HashMap<>();
        carried.put("deviceStore", choice.get("deviceStore"));
        if (choice.get("deviceName") != null) carried.put("deviceName", choice.get("deviceName"));
        ResponseEntity<Map<String, Object>> out = finishLogin(user, user.getUsername(), carried,
                Boolean.TRUE.equals(choice.get("rememberMe")), request, response, res);
        if (out.getStatusCode().is2xxSuccessful() && choice.get("email") instanceof String email) {
            loginProtection.recordSuccess(request, email, user.getClientId(), "/login");
        }
        return out;
    }

    /**
     * Mobile Phase 6: signs the app in with its device secret (the credential
     * {@code /login} returned when Remember me was ticked in the app shell). Same
     * eligibility checks, audit and throttling as a cookie auto-login; on success the
     * secret is rotated and the new value returned as {@code deviceToken}. A refused or
     * unknown secret answers {@code status: "none"} and the app discards its copy.
     *
     * <p>Body: {@code { "token": "<secret>" }}. Public (whitelisted in AuthFilter) like
     * {@code /api/auth/check-remember}.
     */
    @ResponseBody
    @PostMapping("/api/auth/device-login")
    public ResponseEntity<Map<String, Object>> deviceLogin(@RequestBody(required = false) Map<String, Object> body,
                                                            HttpServletRequest request,
                                                            HttpServletResponse response) {
        Map<String, Object> res = new HashMap<>();
        String raw = body != null && body.get("token") instanceof String t ? t.trim() : "";
        if (raw.isEmpty() || !isAppShell(request)) {
            res.put("status", "none");
            return ResponseEntity.ok(res);
        }

        // Same brute-force gate as a password login, keyed by IP (no username yet).
        LoginProtectionService.GuardResult guard = loginProtection.check(request, "");
        if (guard.blocked()) {
            loginProtection.recordBlockedAttempt(request, "", "/api/auth/device-login");
            res.put("status", "none");
            res.put("blocked", true);
            return ResponseEntity.status(429).header("Retry-After", String.valueOf(guard.retryAfterSeconds())).body(res);
        }

        RememberMeService.Resolved resolved = rememberMe.resolveSecret(raw, request).orElse(null);
        if (resolved == null) {
            loginProtection.recordFailure(request, "", "unknown or revoked device token", null, "/api/auth/device-login");
            res.put("status", "none");
            return ResponseEntity.ok(res);
        }
        String refusal = autoLoginRefusal(resolved.user(), request);
        if (refusal != null) {
            LOG.warn("Device login refused for username='{}' — {}", resolved.user().getUsername(), refusal);
            rememberMe.revokeSecret(raw);
            res.put("status", "none");
            return ResponseEntity.ok(res);
        }
        String ageBlock = ageRefusal(resolved.user());            // Kids Portal 13+ rule
        if (ageBlock != null) {
            LOG.warn("Device login refused for signup {} — Kids Portal age rule", resolved.user().getId());
            rememberMe.revokeSecret(raw);
            forgetStoredSignIns(resolved.user(), request, null);
            res.put("status",  "none");
            res.put("code",    KidsPortalEligibility.CODE);
            res.put("message", ageBlock);
            return ResponseEntity.ok(res);
        }

        HttpSession session = establishAutoLoginSession(resolved.user(), request, res);
        if (isAppShell(request) && RoleGuard.isKidsPortalSession(session)) {   // Mobile Phase 3 (M6)
            session.invalidate();
            rememberMe.revokeSecret(raw);
            res.clear();
            res.put("status", "none");
            res.put("message", KIDS_PORTAL_APP_MESSAGE);
            return ResponseEntity.ok(res);
        }
        securityAudit.recordLogin(request, resolved.user().getUsername(), resolved.user().getClientId(), session);
        res.put("deviceToken", rememberMe.rotateSecret(resolved.token()));
        return ResponseEntity.ok(res);
    }

    /**
     * Why a remembered credential may NOT sign in right now, or null when it may:
     * inactive/deleted login, disabled staff user, no valid subscription, blocked demo
     * window, lapsed church (shared by the cookie and device paths).
     */
    private String autoLoginRefusal(SignUp user, HttpServletRequest request) {
        if (user == null || Boolean.FALSE.equals(user.getActive())) return "login inactive";
        boolean isChurch   = Boolean.TRUE.equals(user.getChurch());
        String  cid4check  = user.getClientId() != null ? user.getClientId() : "";
        boolean isMbrAcct  = cid4check.toUpperCase().startsWith("MBR");
        if (!isMbrAcct && !isChurch) {
            AppUser staffUser = appUserRepository.findByUserIdAndDeleteFlagFalse(cid4check).orElse(null);
            if (staffUser == null || !staffUser.isEnabled()) return "staff user disabled or deleted";
        }
        if (!isMbrAcct) {
            int validCount = isChurch
                    ? loginRepository.countValidChurchLogin(user.getUsername())
                    : loginRepository.countValidNonChurchLogin(user.getUsername());
            if (validCount == 0) return "no valid subscription";
        }
        return reissueBlockReason(user, isChurch, cid4check, isMbrAcct);
    }

    /** Fresh session + the normal login payload for an auto-login (cookie or device). */
    private HttpSession establishAutoLoginSession(SignUp user, HttpServletRequest request, Map<String, Object> res) {
        HttpSession existing = request.getSession(false);
        if (existing != null) existing.invalidate();
        HttpSession session = request.getSession(true);
        buildResponse(res, user, Boolean.TRUE.equals(user.getChurch()), session);
        com.churchgeniuspro.ai.consent.AppShellDetector.markSession(request, session);   // D6 sticky app flag
        return session;
    }

    /**
     * Auto-login endpoint: reads the {@code rememberToken} cookie, validates it against
     * the database, rebuilds the session, and returns the same payload as a normal login.
     *
     * <p>Called by login.html on page load when the cookie is present.
     */
    @ResponseBody
    @GetMapping("/api/auth/check-remember")
    public ResponseEntity<Map<String, Object>> checkRemember(HttpServletRequest request,
                                                              HttpServletResponse response) {
        Map<String, Object> res = new HashMap<>();

        if (RememberMeService.readCookie(request) == null) {
            res.put("status", "none");
            return ResponseEntity.ok(res);
        }

        // Per-device row (or a legacy signup.remember value, migrated on the spot).
        RememberMeService.Resolved resolved = rememberMe.resolve(request).orElse(null);
        SignUp user = resolved == null ? null : resolved.user();
        String refusal = autoLoginRefusal(user, request);
        if (refusal != null) {
            if (user != null) LOG.warn("Remember-me refused for username='{}' — {}", user.getUsername(), refusal);
            rememberMe.revokeCurrent(request, response);
            res.put("status", "none");
            return ResponseEntity.ok(res);
        }
        String ageBlock = ageRefusal(user);                       // Kids Portal 13+ rule
        if (ageBlock != null) {
            LOG.warn("Remember-me refused for signup {} — Kids Portal age rule", user.getId());
            forgetStoredSignIns(user, request, response);
            res.put("status",  "none");
            res.put("code",    KidsPortalEligibility.CODE);
            res.put("message", ageBlock);
            return ResponseEntity.ok(res);
        }

        HttpSession session = establishAutoLoginSession(user, request, res);

        if (isAppShell(request) && RoleGuard.isKidsPortalSession(session)) {   // Mobile Phase 3 (M6)
            session.invalidate();
            rememberMe.revokeCurrent(request, response);
            res.clear();
            res.put("status", "none");
            res.put("message", KIDS_PORTAL_APP_MESSAGE);
            return ResponseEntity.ok(res);
        }

        // A remember-me auto-login is still a sign-in and belongs in the audit trail —
        // arguably more so, since it happens without anyone typing a password.
        securityAudit.recordLogin(request, user.getUsername(), user.getClientId(), session);

        // Rotate the credential (new cookie value, sliding 30-day expiry).
        rememberMe.rotate(resolved.token(), response);

        return ResponseEntity.ok(res);
    }

    /**
     * Resolves an encrypted clientId token (from a login link) to its username.
     * Used by the login page to pre-fill the username field when a member arrives
     * via the approval email link: {@code /login?clientId=<encrypted>}.
     *
     * <p>This endpoint is public (whitelisted in {@code AuthFilter}).
     */
    @ResponseBody
    @GetMapping("/api/auth/resolve-client-id")
    public ResponseEntity<Map<String, Object>> resolveClientId(
            @RequestParam String token) {
        Map<String, Object> res = new HashMap<>();
        try {
            // The registration token minted at approval — the same value the church-owner
            // registration link carries. Nothing is decrypted.
            String plainClientId = serviceClientRepository
                    .findByRegistrationTokenAndStatusAndDeleteFlagFalse(token.trim(), "Active")
                    .map(com.churchgeniuspro.hibernate.ServiceClient::getClientId).orElse(null);
            if (plainClientId == null) { res.put("found", false); return ResponseEntity.ok(res); }
            SignUp signup = loginRepository.findByClientId(plainClientId).orElse(null);
            if (signup == null || Boolean.TRUE.equals(signup.getDeleted())) {
                res.put("found", false);
                return ResponseEntity.ok(res);
            }
            res.put("found",    true);
            res.put("username", signup.getUsername());
            return ResponseEntity.ok(res);
        } catch (Exception e) {
            res.put("found", false);
            return ResponseEntity.ok(res);
        }
    }

    /**
     * Logout endpoint: revokes THIS device's remember-me credential (other devices keep
     * theirs), deactivates this device's push subscription when the page tells us its
     * endpoint (Phase 1, M3), then invalidates the session.
     *
     * <p>Optional JSON body: {@code { "pushEndpoint": "https://fcm.googleapis.com/..." }}.
     * The endpoint is the browser's own unguessable push URL; deactivating it is what
     * {@code /api/push/unsubscribe} already allows for any signed-in user. Carrying it in
     * the logout request means one round trip and no ordering problem — a logout never
     * waits on, or fails because of, the push lookup.
     */
    @ResponseBody
    @PostMapping("/api/auth/logout")
    public ResponseEntity<Map<String, Object>> logout(@RequestBody(required = false) Map<String, Object> body,
                                                       HttpServletRequest request,
                                                       HttpServletResponse response) {
        deactivatePushEndpoint(body);
        // Mobile Phase 6: the app sends its device secret so this device's credential dies
        // with the session (other devices keep theirs, exactly like the cookie path).
        if (body != null && body.get("deviceToken") instanceof String dt) rememberMe.revokeSecret(dt);

        // Capture session info before invalidation for logout log
        HttpSession session = request.getSession(false);
        if (session != null) {
            // Must run before invalidate() — the church name, role and username all live on
            // the session, and the session hash is what ties this line to its LOGIN entry.
            securityAudit.recordLogout(request, session);
            session.invalidate();
        }

        rememberMe.revokeCurrent(request, response);

        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    /** Shared with {@code SessionController./api/logout}: deactivate the device's push row. */
    void deactivatePushEndpoint(Map<String, Object> body) {
        if (body == null) return;
        Object ep = body.get("pushEndpoint");
        if (ep instanceof String endpoint && !endpoint.isBlank() && endpoint.length() <= 2048) {
            try {
                pushSubRepo.deactivateByEndpoint(endpoint.trim());
            } catch (Exception e) {
                LOG.warn("Logout: could not deactivate push subscription — {}", e.getMessage());
            }
        }
    }

    /**
     * Returns all accounts in the current session user's link-group.
     * Works for ALL account types (church, staff, member).
     *
     * <p>Response list items include enough info to render the switcher:
     * {@code { type, signupId, appUserId?, memberRef?, firstName, lastName,
     *           role, hasActiveLogin, isCurrent }}
     *
     * <p>Returns an empty list when no link-group exists.
     */
    @ResponseBody
    @GetMapping("/api/auth/linked-accounts")
    public ResponseEntity<java.util.List<Map<String, Object>>> getLinkedAccounts(
            HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) return ResponseEntity.ok(java.util.List.of());

        // Determine the current user's signup record to find their link_group
        String currentClientId = str(session.getAttribute("clientId")); // MBR… or CHR… or USR…
        boolean isChurch = Boolean.TRUE.equals(session.getAttribute("church")) ||
                           "true".equalsIgnoreCase(str(session.getAttribute("church")));
        boolean isMember = currentClientId.toUpperCase().startsWith("MBR");

        String linkGroup = null;

        if (isMember || isChurch) {
            // member or church accounts: link_group lives on signup.link_group
            SignUp signup = loginRepository.findByClientId(currentClientId).orElse(null);
            if (signup != null) linkGroup = signup.getLinkGroup();
        } else {
            // staff accounts: link_group lives on app_user.link_group
            Object appUserIdAttr = session.getAttribute("appUserId");
            if (appUserIdAttr instanceof Integer appUserId) {
                AppUser appUser = appUserRepository.findById(appUserId).orElse(null);
                if (appUser != null) linkGroup = appUser.getLinkGroup();
            }
        }

        if (linkGroup == null || linkGroup.isBlank()) return ResponseEntity.ok(java.util.List.of());

        // Collect all members of this link-group from both tables
        java.util.List<Map<String, Object>> results = new java.util.ArrayList<>();

        // 1. Staff app_users in this link-group
        java.util.List<AppUser> linkedUsers = appUserRepository.findByLinkGroupAndDeleteFlagFalse(linkGroup);
        java.util.Set<String> activeLoginIds = linkedUsers.isEmpty() ? java.util.Set.of() :
                loginRepository.findActiveSignupsByUserIds(
                        linkedUsers.stream().map(AppUser::getUserId).collect(java.util.stream.Collectors.toList())
                ).stream().map(SignUp::getClientId).collect(java.util.stream.Collectors.toSet());

        Object currentAppUserIdAttr = session.getAttribute("appUserId");
        Integer currentAppUserId = currentAppUserIdAttr instanceof Integer i ? i : null;

        for (AppUser u : linkedUsers) {
            boolean isCurrent = u.getId().equals(currentAppUserId);
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("type",          "staff");
            m.put("appUserId",     u.getId());
            m.put("firstName",     u.getFirstName());
            m.put("lastName",      u.getLastName());
            m.put("role",          u.getRole());
            m.put("enabled",       u.isEnabled());
            // hasActiveLogin is true as long as the signup record is active (not revoked).
            // Disabled accounts keep their signup active, so they remain switchable.
            m.put("hasActiveLogin", activeLoginIds.contains(u.getUserId()));
            m.put("isCurrent",     isCurrent);
            results.add(m);
        }

        // 2. Signup records (member/church) in this link-group
        java.util.List<SignUp> linkedSignups = loginRepository.findByLinkGroup(linkGroup);
        for (SignUp s : linkedSignups) {
            boolean isCurrent = currentClientId.equals(s.getClientId());
            String cid = s.getClientId() != null ? s.getClientId() : "";
            boolean isMbrSignup = cid.toUpperCase().startsWith("MBR");

            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("type",          isMbrSignup ? "member" : "church");
            m.put("signupId",      s.getId());
            m.put("memberRef",     s.getClientId());
            m.put("hasActiveLogin", Boolean.TRUE.equals(s.getActive()) && (s.getDeleted() == null || !s.getDeleted()));
            m.put("isCurrent",     isCurrent);

            if (isMbrSignup) {
                FamilyMember fm = familyMemberRepository.findByMemberRef(cid).orElse(null);
                m.put("firstName", fm != null ? fm.getFirstName() : "");
                m.put("lastName",  fm != null ? fm.getLastName()  : "");
                m.put("role",      "Member");
            } else {
                m.put("firstName", s.getUsername());
                m.put("lastName",  "");
                m.put("role",      "Church");
            }
            results.add(m);
        }

        return ResponseEntity.ok(results);
    }

    /**
     * Universal account-switch endpoint — works for ALL account types.
     *
     * <p>Body: {@code { "targetSignupId": 5 }}  (for member/church accounts)
     *      OR {@code { "targetAppUserId": 3 }}  (for staff accounts — existing behaviour)
     *
     * <p>Invalidates the current session, creates a new one and returns the same
     * payload as a normal login.  The link-group membership is verified before
     * switching.
     *
     * <p>Church accounts CAN switch (unlike the old switch-role endpoint that rejected them).
     */
    @ResponseBody
    @PostMapping("/api/auth/switch-account")
    public ResponseEntity<Map<String, Object>> switchAccount(@RequestBody Map<String, Object> body,
                                                              HttpServletRequest request,
                                                              HttpServletResponse response) {
        Map<String, Object> res = new java.util.HashMap<>();

        HttpSession currentSession = request.getSession(false);
        if (currentSession == null || currentSession.getAttribute("username") == null) {
            res.put("error", "Not authenticated.");
            return ResponseEntity.status(401).body(res);
        }

        String currentClientId = str(currentSession.getAttribute("clientId"));
        boolean isChurch = Boolean.TRUE.equals(currentSession.getAttribute("church")) ||
                           "true".equalsIgnoreCase(str(currentSession.getAttribute("church")));
        boolean isMember = currentClientId.toUpperCase().startsWith("MBR");

        // Determine current user's link_group
        String currentLinkGroup = null;
        if (isMember || isChurch) {
            SignUp currentSignup = loginRepository.findByClientId(currentClientId).orElse(null);
            if (currentSignup != null) currentLinkGroup = currentSignup.getLinkGroup();
        } else {
            Object appUserIdAttr = currentSession.getAttribute("appUserId");
            if (appUserIdAttr instanceof Integer appUserId) {
                AppUser currentUser = appUserRepository.findById(appUserId).orElse(null);
                if (currentUser != null) currentLinkGroup = currentUser.getLinkGroup();
            }
        }

        if (currentLinkGroup == null || currentLinkGroup.isBlank()) {
            res.put("error", "No linked accounts found.");
            return ResponseEntity.status(403).body(res);
        }

        // Determine target account type
        Object rawTargetSignupId  = body.get("targetSignupId");
        Object rawTargetAppUserId = body.get("targetAppUserId");

        if (rawTargetSignupId != null) {
            // ── Switch to a member or church signup account ────────────────
            int targetSignupId;
            try {
                targetSignupId = rawTargetSignupId instanceof Number n
                        ? n.intValue() : Integer.parseInt(String.valueOf(rawTargetSignupId));
            } catch (NumberFormatException e) {
                res.put("error", "targetSignupId must be a number.");
                return ResponseEntity.status(400).body(res);
            }

            SignUp targetSignup = loginRepository.findById(targetSignupId).orElse(null);
            if (targetSignup == null) {
                res.put("error", "Target account not found.");
                return ResponseEntity.status(404).body(res);
            }
            if (!currentLinkGroup.equals(targetSignup.getLinkGroup())) {
                res.put("error", "These accounts are not linked.");
                return ResponseEntity.status(403).body(res);
            }
            if (Boolean.FALSE.equals(targetSignup.getActive()) || Boolean.TRUE.equals(targetSignup.getDeleted())) {
                res.put("error", "Target account is inactive.");
                return ResponseEntity.status(403).body(res);
            }

            String ageBlock = ageRefusal(targetSignup);           // Kids Portal 13+ rule
            if (ageBlock != null) {
                res.put("error", ageBlock);
                res.put("code",  KidsPortalEligibility.CODE);
                return ResponseEntity.status(403).body(res);
            }

            boolean targetIsChurch = Boolean.TRUE.equals(targetSignup.getChurch());
            currentSession.invalidate();
            HttpSession newSession = request.getSession(true);
            buildResponse(res, targetSignup, targetIsChurch, newSession);
            com.churchgeniuspro.ai.consent.AppShellDetector.markSession(request, newSession);   // D6 sticky app flag
            return ResponseEntity.ok(res);

        } else if (rawTargetAppUserId != null) {
            // ── Switch to a staff app_user account ───────────────────────
            int targetAppUserId;
            try {
                targetAppUserId = rawTargetAppUserId instanceof Number n
                        ? n.intValue() : Integer.parseInt(String.valueOf(rawTargetAppUserId));
            } catch (NumberFormatException e) {
                res.put("error", "targetAppUserId must be a number.");
                return ResponseEntity.status(400).body(res);
            }

            AppUser targetUser = appUserRepository.findById(targetAppUserId).orElse(null);
            if (targetUser == null) {
                res.put("error", "Target account not found.");
                return ResponseEntity.status(404).body(res);
            }
            if (!currentLinkGroup.equals(targetUser.getLinkGroup())) {
                res.put("error", "These accounts are not linked.");
                return ResponseEntity.status(403).body(res);
            }
            // Deleted accounts may never be switched to; disabled accounts CAN be switched
            // to (the user was previously linked and should still be able to reach that account).
            if (targetUser.isDeleteFlag()) {
                res.put("error", "Target account has been deleted.");
                return ResponseEntity.status(403).body(res);
            }

            // findActiveSignupByUserId requires signup.active = true.  For a disabled app_user
            // the signup record may still be active, so we look it up without an enabled check.
            SignUp targetSignup = loginRepository.findActiveSignupByUserId(targetUser.getUserId()).orElse(null);
            if (targetSignup == null) {
                res.put("error", "Target account has no active login credentials.");
                return ResponseEntity.status(403).body(res);
            }

            // Skip the subscription/service-client validation for disabled accounts —
            // they were already verified when originally linked.
            if (targetUser.isEnabled()) {
                int validCount = loginRepository.countValidNonChurchLogin(targetSignup.getUsername());
                if (validCount == 0) {
                    res.put("error", "Target account access is restricted.");
                    return ResponseEntity.status(403).body(res);
                }
            }
            // ...and the demo/trial window for the account being switched TO. A
            // switch builds a full session, so skipping this check made it a way
            // around a block that the password path enforces.
            String switchBlock = reissueBlockReason(targetSignup, false, targetUser.getUserId(), false);
            if (switchBlock != null) {
                res.put("error", switchBlock);
                return ResponseEntity.status(403).body(res);
            }

            currentSession.invalidate();
            HttpSession newSession = request.getSession(true);
            buildResponse(res, targetSignup, false, newSession);
            com.churchgeniuspro.ai.consent.AppShellDetector.markSession(request, newSession);   // D6 sticky app flag
            return ResponseEntity.ok(res);
        }

        res.put("error", "targetSignupId or targetAppUserId is required.");
        return ResponseEntity.status(400).body(res);
    }

    /**
     * Switches the active session to a different role that belongs to the same
     * link-group as the currently authenticated user.
     *
     * <p>Request body: {@code { "targetAppUserId": 5 }}
     * <p>Success: invalidates the current session, creates a new one for the
     * target user, and returns the same payload as a normal login so the
     * frontend can update localStorage and navigate to /home.
     * <p>Requires the current session to belong to a non-church app_user.
     */
    @ResponseBody
    @PostMapping("/api/auth/switch-role")
    public ResponseEntity<Map<String, Object>> switchRole(@RequestBody Map<String, Object> body,
                                                           HttpServletRequest request,
                                                           HttpServletResponse response) {
        Map<String, Object> res = new HashMap<>();

        // ── Validate current session ───────────────────────────────────────
        HttpSession currentSession = request.getSession(false);
        if (currentSession == null || currentSession.getAttribute("username") == null) {
            res.put("error", "Not authenticated.");
            return ResponseEntity.status(401).body(res);
        }

        // Only non-church (staff) accounts participate in role switching
        Object churchAttr = currentSession.getAttribute("church");
        boolean isChurch = Boolean.TRUE.equals(churchAttr) ||
                           "true".equalsIgnoreCase(String.valueOf(churchAttr));
        if (isChurch) {
            res.put("error", "Role switching is not available for church accounts.");
            return ResponseEntity.status(403).body(res);
        }

        Object currentAppUserIdAttr = currentSession.getAttribute("appUserId");
        if (!(currentAppUserIdAttr instanceof Integer currentAppUserId)) {
            res.put("error", "Role switching is not available for this account.");
            return ResponseEntity.status(403).body(res);
        }

        // ── Resolve target app_user ────────────────────────────────────────
        Object rawTarget = body.get("targetAppUserId");
        if (rawTarget == null) {
            res.put("error", "targetAppUserId is required.");
            return ResponseEntity.status(400).body(res);
        }
        Integer targetAppUserId;
        try {
            targetAppUserId = rawTarget instanceof Number n
                    ? n.intValue()
                    : Integer.parseInt(String.valueOf(rawTarget));
        } catch (NumberFormatException e) {
            res.put("error", "targetAppUserId must be a number.");
            return ResponseEntity.status(400).body(res);
        }

        if (targetAppUserId.equals(currentAppUserId)) {
            res.put("error", "Already logged in as this account.");
            return ResponseEntity.status(400).body(res);
        }

        AppUser currentUser = appUserRepository.findById(currentAppUserId).orElse(null);
        AppUser targetUser  = appUserRepository.findById(targetAppUserId).orElse(null);

        if (currentUser == null || targetUser == null) {
            res.put("error", "Account not found.");
            return ResponseEntity.status(404).body(res);
        }

        // ── Verify shared link-group ───────────────────────────────────────
        String currentLinkGroup = currentUser.getLinkGroup();
        if (currentLinkGroup == null || !currentLinkGroup.equals(targetUser.getLinkGroup())) {
            res.put("error", "These accounts are not linked.");
            return ResponseEntity.status(403).body(res);
        }

        if (targetUser.isDeleteFlag() || !targetUser.isEnabled()) {
            res.put("error", "The target account is inactive or has been removed.");
            return ResponseEntity.status(403).body(res);
        }

        // ── Find target signup (signup.client_id = targetUser.userId) ──────
        SignUp targetSignup = loginRepository.findActiveSignupByUserId(targetUser.getUserId()).orElse(null);
        if (targetSignup == null) {
            res.put("error", "The target account has no active login credentials.");
            return ResponseEntity.status(403).body(res);
        }

        // ── Validate subscription still active ─────────────────────────────
        int validCount = loginRepository.countValidNonChurchLogin(targetSignup.getUsername());
        if (validCount == 0) {
            res.put("error", "Target account access is restricted. Please contact your administrator.");
            return ResponseEntity.status(403).body(res);
        }

        // ── ...and this role's own demo/trial window ───────────────────────
        String roleBlock = reissueBlockReason(targetSignup, false, targetUser.getUserId(), false);
        if (roleBlock != null) {
            res.put("error", roleBlock);
            return ResponseEntity.status(403).body(res);
        }

        // ── Invalidate current session and start a new one ─────────────────
        currentSession.invalidate();
        HttpSession newSession = request.getSession(true);

        buildResponse(res, targetSignup, false, newSession);

        com.churchgeniuspro.ai.consent.AppShellDetector.markSession(request, newSession);   // D6 sticky app flag
        res.put("status", "success");

        return ResponseEntity.ok(res);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * The checks a session rebuilt WITHOUT a password must still pass: this login's
     * demo/trial window, and (for a member portal) the owning church's expiry.
     *
     * <p>{@code login()} performs both inline. Remember-me, account switching and
     * role switching each build a full session too, and each used to perform
     * neither — so the one path that asked for a password was the only one these
     * rules governed. Factored out here rather than copied three more times.
     *
     * <p>Fails OPEN, exactly as the sign-in path does: only a window or a
     * subscription we can positively read as finished refuses the session.
     *
     * @return the reason to refuse, or {@code null} to continue
     */
    private String reissueBlockReason(SignUp user, boolean isChurch, String clientIdForCheck, boolean isMember) {
        try {
            String org = null;
            if (isChurch) {
                org = clientIdForCheck;
            } else if (isMember) {
                FamilyMember fm = familyMemberRepository.findByMemberRef(clientIdForCheck).orElse(null);
                if (fm != null) org = fm.getAppClientId();
            } else {
                AppUser staff = appUserRepository.findByUserIdAndDeleteFlagFalse(clientIdForCheck).orElse(null);
                if (staff != null) org = staff.getClientId();
            }

            if (demoAccess.isDemoClient(org)) {
                var window = demoAccess.ensureWindow(user.getId(), org, user.getUsername());
                if (!window.isUsable()) {
                    return "Your demo/trial access has expired. Please contact "
                         + "support@churchgeniuspro.com if you have any questions "
                         + "or would like to continue using the application.";
                }
            }
            if (isMember) {
                String expired = expiredSubscriptionMessage(org);
                if (expired != null) return expired;
            }
        } catch (Exception e) {
            LOG.warn("Session re-issue checks skipped for username='{}' — {}", user.getUsername(), e.getMessage());
        }
        return null;
    }

    /**
     * Returns a message explaining that {@code orgClientId}'s subscription has expired, or
     * {@code null} when it has not — or when we cannot tell.
     *
     * <p>The test is deliberately the date alone, and delegates to
     * {@link SubscriptionService#isExpired} — the one definition of "expired", written to
     * match {@code countValidChurchLogin} / {@code countValidNonChurchLogin}
     * ({@code end_date > current_date}) — so this can never claim a subscription has lapsed
     * while those queries still let the login through. It does <em>not</em> look at
     * {@code status}: a subscription that is dated valid but marked inactive has been
     * suspended rather than expired, and for member accounts — which no query gated before
     * this change — blocking on status would lock out people over a field that was never
     * part of their sign-in.
     *
     * <p><b>Fails open by design.</b> A missing clientId, a missing {@code service_client}
     * row or a null end date all return {@code null}, which only ever means "do not
     * attribute this to expiry" — for staff and church accounts the login has already been
     * refused by the count queries and simply keeps the generic message, and for member
     * accounts it means the sign-in proceeds exactly as it did before. No login that used
     * to work can be blocked by a gap in this lookup.
     */
    private String expiredSubscriptionMessage(String orgClientId) {
        if (orgClientId == null || orgClientId.isBlank()) return null;
        ServiceClient sc = serviceClientRepository.findByClientId(orgClientId).orElse(null);
        if (sc == null) return null;
        if (Boolean.TRUE.equals(sc.getDeleteFlag())) return null;   // removed, not expired

        LocalDate end = sc.getEndDate();
        if (!SubscriptionService.isExpired(end, com.churchgeniuspro.util.AppClock.today())) return null;

        return "This subscription expired on " + end + " and access has ended. "
             + "Please contact your administrator to renew it.";
    }

    /**
     * Kids Portal 13+ rule (2026-11-04): why this login may NOT sign in, or null when it
     * may. Only member/child portal logins ({@code MBR…}) are checked; the date of birth
     * is the church's family record ({@link KidsPortalEligibility}).
     *
     * <p>A lookup error does not block the sign-in (same rule as the subscription check:
     * a lookup problem must never cost a member their sign-in). That is safe for this
     * rule because {@link #buildResponse} reads the same record: when it cannot, the
     * session gets no {@code memberId}, so it is never a Kids Portal session, and the
     * open-session check ({@code KidsPortalAgeFilter}) re-reads the record later.
     */
    String ageRefusal(SignUp user) {
        if (user == null || user.getClientId() == null
                || !user.getClientId().toUpperCase().startsWith("MBR")) return null;
        try {
            FamilyMember fm = familyMemberRepository.findByMemberRef(user.getClientId()).orElse(null);
            return KidsPortalEligibility.message(fm);
        } catch (Exception e) {
            LOG.warn("[KidsPortalAge] eligibility check failed for signup {} — not blocking: {}",
                    user.getId(), com.churchgeniuspro.util.LogSafe.exception(e));
            return null;
        }
    }

    /** Refused for age: no remembered browser or app sign-in may stay stored for this login (D2). */
    private void forgetStoredSignIns(SignUp user, HttpServletRequest request, HttpServletResponse response) {
        try {
            if (response != null) rememberMe.revokeCurrent(request, response);
            if (user != null && user.getId() != null) rememberMe.revokeAllFor(user.getId());
        } catch (Exception e) {
            LOG.warn("[KidsPortalAge] could not revoke stored sign-ins for signup {}: {}",
                    user == null ? null : user.getId(), com.churchgeniuspro.util.LogSafe.exception(e));
        }
    }

    /**
     * Resolves the organisation that owns a member/child portal login, or {@code null} when
     * it cannot be determined.
     *
     * <p>Mirrors the lookup {@link #buildResponse} performs for member accounts —
     * {@code signup.client_id} is the {@code MBR…} token stored as
     * {@code family_member.member_ref}, and the organisation is the family's
     * {@code app_client_id} — including the email fallback for members whose
     * {@code member_ref} was never populated, so the check does not fire on a linkage gap
     * that the login itself would have healed a moment later.
     */
    private String resolveMemberOrgClientId(String memberRef, String usernameEmail) {
        try {
            FamilyMember fm = familyMemberRepository.findByMemberRef(memberRef).orElse(null);
            if (fm == null && usernameEmail != null && !usernameEmail.isBlank()) {
                var candidates = familyMemberRepository.findActiveByEmail(usernameEmail);
                if (!candidates.isEmpty()) fm = candidates.get(0);
            }
            if (fm == null) return null;
            return fm.getFamily() != null ? fm.getFamily().getAppClientId() : fm.getAppClientId();
        } catch (Exception e) {
            // Fail open — a lookup problem must never cost a member their sign-in.
            LOG.warn("Could not resolve owning organisation for portal login: {}", e.toString());
            return null;
        }
    }

    /**
     * Populates the response map and session with user data.
     *
     * <p>Session attributes set for every login:
     * <ul>
     *   <li>{@code clientId}    — client_id from signup table</li>
     *   <li>{@code churchName}  — church_name from church_registration table</li>
     *   <li>{@code subscription}— subscription_type from service_client table</li>
     *   <li>{@code role}        — "church" when clientId starts with "CHR",
     *                             otherwise the app_user role (SuperAdmin, Admin, …)</li>
     *   <li>{@code username}    — username from signup table (set for CHR accounts and
     *                             all staff accounts)</li>
     * </ul>
     */
    private void buildResponse(Map<String, Object> res, SignUp user,
                               boolean isChurch, HttpSession session) {
        String clientId = user.getClientId() != null ? user.getClientId() : "";

        res.put("status",   "success");
        res.put("clientId", clientId);
        res.put("username", user.getUsername());
        res.put("church",   isChurch);
        res.put("churchId", user.getChurchId() != null ? user.getChurchId() : "");

        // Member role uses /memberHome; all others use existing logic
        boolean isMember = clientId.toUpperCase().startsWith("MBR");
        res.put("redirect", isChurch ? "/viewusers" : (isMember ? "/memberHome" : "/home"));

        session.setAttribute("clientId",  clientId);
        session.setAttribute("username",  user.getUsername());
        // App Store readiness D6: the individual login (signup.id) AI consent is recorded against.
        session.setAttribute(com.churchgeniuspro.ai.consent.AiConsentService.SESSION_LOGIN_ID, user.getId());
        // The password version this session signs in with (see util.CredentialSessions): a later password change
        // or reset ends it. Every way in — password, remember-me / device token, switch account — passes here.
        com.churchgeniuspro.util.CredentialSessions.stamp(session, user);
        session.setAttribute("church",    isChurch);
        session.setAttribute("churchId",  user.getChurchId() != null ? String.valueOf(user.getChurchId()) : "");

        // ── Determine the client ID to use for service_client lookup ──────────
        // For church accounts it is their own clientId.
        // For staff accounts we resolve it after finding the AppUser below.
        String subscriptionClientId = null;

        if (isChurch) {
            // ── Church account ─────────────────────────────────────────────────
            if (!clientId.isBlank()) {
                ChurchRegistration church = churchRegistrationRepository
                        .findByClientIdAndDeleteFlagFalse(clientId)
                        .orElse(null);
                if (church != null) {
                    String churchName = church.getChurchName() != null ? church.getChurchName() : "";
                    res.put("churchName", churchName);
                    session.setAttribute("churchName", churchName);
                }
            }
            subscriptionClientId = clientId;

            // If the client_id starts with "CHR", set role = "church" and store username
            if (clientId.toUpperCase().startsWith("CHR")) {
                session.setAttribute("role",     "church");
                session.setAttribute("username", user.getUsername());
                res.put("role", "church");
            }

        } else if (isMember) {
            // ── Member account ─────────────────────────────────────────────────
            // signup.client_id = "MBR<uuid-token>" = family_member.member_ref.
            // Look up the family member directly by memberRef — no integer signupRef needed.
            // Always set role=Member so the session is valid regardless of linkage state.
            session.setAttribute("role", "Member");
            res.put("role", "Member");
            try {
                // clientId is the MBR<uuid> token — find the matching FamilyMember directly.
                //
                // There used to be a "self-heal" here: when no member carried this
                // memberRef, the login matched the username against family_member.email
                // across EVERY church and stamped the memberRef onto the first hit. That
                // turned any signup row into a session as whichever member shared the
                // email — in any tenant. A member is now bound to a signup only by the
                // flows that verify the person (member signup OTP, membership-form OTP,
                // admin link-signup); login never writes to family_member.
                FamilyMember fm = familyMemberRepository.findByMemberRef(clientId).orElse(null);

                if (fm != null) {
                    String appClientId = fm.getFamily() != null ? fm.getFamily().getAppClientId() : fm.getAppClientId();
                    String memberRole  = fm.getRole() != null ? fm.getRole() : "Member";
                    res.put("firstName",    fm.getFirstName());
                    res.put("lastName",     fm.getLastName());
                    res.put("appClientId",  appClientId);
                    res.put("memberId",     fm.getId());
                    res.put("memberRole",   memberRole);
                    session.setAttribute("firstName",    fm.getFirstName());
                    session.setAttribute("lastName",     fm.getLastName());
                    session.setAttribute("appClientId",  appClientId);
                    session.setAttribute("memberId",     fm.getId());
                    session.setAttribute("memberRole",   memberRole);
                    // Store member portal privileges in session so RoleGuard can enforce
                    // page-level access without a DB lookup on every request.
                    // Null means "no restrictions" — all member tabs allowed.
                    session.setAttribute("memberPrivileges", fm.getMemberPrivileges());

                    subscriptionClientId = appClientId;

                    if (appClientId != null && !appClientId.isBlank()) {
                        ChurchRegistration church = churchRegistrationRepository
                                .findByClientIdAndDeleteFlagFalse(appClientId)
                                .orElse(null);
                        if (church != null) {
                            String churchName = church.getChurchName() != null ? church.getChurchName() : "";
                            res.put("churchName", churchName);
                            session.setAttribute("churchName", churchName);
                        }
                    }
                }
                // clientId (MBR...) is stored in session as "clientId" by the common block above
            } catch (Exception ignored) { /* defensive — should not throw */ }

        } else {
            // ── Staff account ──────────────────────────────────────────────────
            // signup.client_id → match app_user.user_id → resolve app_user.client_id (church's clientId)
            if (!clientId.isBlank()) {
                AppUser appUser = appUserRepository
                        .findByUserIdAndDeleteFlagFalse(clientId)
                        .orElse(null);
                if (appUser != null) {
                    String appClientId = appUser.getClientId();
                    res.put("firstName",   appUser.getFirstName());
                    res.put("lastName",    appUser.getLastName());
                    res.put("role",        appUser.getRole());
                    res.put("appClientId", appClientId);
                    res.put("appUserId",   appUser.getId());
                    session.setAttribute("firstName",   appUser.getFirstName());
                    session.setAttribute("lastName",    appUser.getLastName());
                    session.setAttribute("role",        appUser.getRole());
                    session.setAttribute("appClientId", appClientId);
                    session.setAttribute("appUserId",   appUser.getId());

                    // Prefer the granular permission map from user_permissions table;
                    // fall back to the legacy app_user.privileges column if no row exists.
                    String privileges = userPermissionsRepository
                            .findByAppUserId(appUser.getId())
                            .map(UserPermissions::getPermissions)
                            .orElse(appUser.getPrivileges());
                    // Nothing saved → the role's defaults, as the Permissions screen shows them
                    // (2026-11-06; before, "nothing saved" meant "everything allowed").
                    privileges = com.churchgeniuspro.util.RolePermissionDefaults.effective(appUser.getRole(), privileges);
                    session.setAttribute("privileges", privileges);

                    subscriptionClientId = appClientId;

                    // Resolve church name: try church_registration first, then service_client
                    if (appClientId != null && !appClientId.isBlank()) {
                        ChurchRegistration church = churchRegistrationRepository
                                .findByClientIdAndDeleteFlagFalse(appClientId)
                                .orElse(null);
                        String churchName = null;
                        if (church != null && church.getChurchName() != null && !church.getChurchName().isBlank()) {
                            churchName = church.getChurchName();
                        } else {
                            // Fallback: look up service_client by client_id
                            ServiceClient sc = serviceClientRepository.findByClientId(appClientId).orElse(null);
                            if (sc != null && sc.getChurchName() != null && !sc.getChurchName().isBlank()) {
                                churchName = sc.getChurchName();
                            }
                        }
                        if (churchName != null) {
                            res.put("churchName", churchName);
                            session.setAttribute("churchName", churchName);
                        }
                    }
                } else {
                    // ── Fallback for accounts with no app_user row ────────────────
                    // Use username as display name and keep whatever role was already
                    // set on the session (or default to the clientId prefix).
                    String fallbackName = user.getUsername() != null ? user.getUsername() : "";
                    res.put("firstName", fallbackName);
                    session.setAttribute("firstName", fallbackName);
                    // role may already be set above (e.g. "church"); only set if missing
                    // A login with no app_user row and no church flag has no role. It used
                    // to default to SuperAdmin here; a missing record must never be a
                    // promotion. "Limited" is the lowest staff role RoleGuard recognises.
                    if (session.getAttribute("role") == null) {
                        session.setAttribute("role", "Limited");
                        res.put("role", "Limited");
                    }
                }
            }
        }

        // ── Subscription type from service_client ─────────────────────────────
        if (subscriptionClientId != null && !subscriptionClientId.isBlank()) {
            serviceClientRepository.findByClientId(subscriptionClientId).ifPresent(sc -> {
                if (sc.getSubscriptionType() != null) {
                    session.setAttribute("subscription", sc.getSubscriptionType());
                    res.put("subscription", sc.getSubscriptionType());
                }
            });
        }

        // The sign-in itself is recorded once, by SecurityAuditService, in security-*.log and
        // login_attempt_log; the former duplicate "[LOGIN] …" line here was removed (2026-10-28
        // logging audit) so usernames are not written to application-*.log as well.

        res.put("status", "success");
    }

    private static String str(Object val) {
        return val != null ? String.valueOf(val) : "";
    }
}
