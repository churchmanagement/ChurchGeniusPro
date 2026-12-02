package com.churchgeniuspro.pastor;

import com.churchgeniuspro.util.RoleGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Who may use Pastor's Corner (2026-12-02, user decisions 4, 5, 7).
 *
 * <p>Pastor's Corner is OPT-IN for every staff role, SuperAdmin included: a staff login may use it
 * only when the church ticked the Pastor's Corner section ({@code pastor}) AND the sub-permission
 * ({@code pastor.*}) for it on the Permissions screen. A never-saved login, or a saved one without
 * the keys, gets nothing — unlike the older keys, where a missing key means "allowed".
 *
 * <ul>
 *   <li>no session → 401 (page: login);</li>
 *   <li>Member Portal, Kids Portal, temporary access, NTAG and external-AI (token) sessions → 403, always;</li>
 *   <li>church login → allowed (it sees its own work and only sermons shared with church staff);</li>
 *   <li>staff (SuperAdmin / Admin / Accountant / User / Limited) → explicit {@code true} required.</li>
 * </ul>
 *
 * <p>The page route and every {@code /api/pastor/**} endpoint call this same rule. Data privacy
 * between logins is separate and lives in the queries: every row is owned by one login
 * ({@link #loginId}) and read back only by that login.
 */
public final class PastorAccess {

    private PastorAccess() {}

    public static final String SECTION         = "pastor";
    public static final String SERMONS         = "pastor.sermons";
    public static final String SERMONS_SHARED  = "pastor.sermons.shared";
    public static final String AI              = "pastor.ai";
    public static final String BIBLE           = "pastor.bible";
    public static final String BOOKS           = "pastor.books";
    public static final String CALENDAR        = "pastor.calendar";
    public static final String INSIGHTS        = "pastor.insights";

    /** Every sub-permission, in Permissions-screen order. */
    public static final List<String> SUB_KEYS = List.of(SERMONS, SERMONS_SHARED, AI, BIBLE, BOOKS, CALENDAR, INSIGHTS);

    /** Subscription feature key (Pro / Trial on by default). */
    public static final String FEATURE = "pastorsCorner";

    static final Set<String> STAFF_ROLES = Set.of("SuperAdmin", "Admin", "Accountant", "User", "Limited");

    /** Outcome of a check: {@code status} 0 = allowed, else 401 / 403 with a sentence for the user. */
    public record Decision(int status, String message) {
        public boolean allowed() { return status == 0; }
    }

    public static final Decision OK = new Decision(0, null);
    static final Decision NO_SESSION = new Decision(401, "Please sign in.");
    static final Decision DENIED = new Decision(403, "Pastor's Corner is not enabled for your login. A church administrator can turn it on under Users → Permissions → Pastor's Corner.");
    static final Decision STAFF_ONLY = new Decision(403, "Pastor's Corner is available to church staff logins only.");

    /**
     * Checks the section, and {@code subKey} too when it is not null.
     */
    public static Decision check(HttpServletRequest request, String subKey) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null) return NO_SESSION;
        boolean member = "Member".equals(role(s)) && s.getAttribute("memberId") != null;
        if (member || RoleGuard.isKidsPortalSession(s)) return STAFF_ONLY;
        if (s.getAttribute("username") == null) return NO_SESSION;
        if (s.getAttribute("tempAccessId") != null || s.getAttribute("ntagCredId") != null) return STAFF_ONLY;
        if (com.churchgeniuspro.mcp.TokenSession.isToken(s) || com.churchgeniuspro.mcp.TokenSession.scopes(s) != null) return STAFF_ONLY;
        if (isChurch(s)) return OK;
        if (!STAFF_ROLES.contains(role(s))) return STAFF_ONLY;
        com.churchgeniuspro.service.PermissionRefresher.refreshIfStale(s);
        Map<String, Object> perms = perms(s);
        if (!Boolean.TRUE.equals(perms.get(SECTION))) return DENIED;
        if (subKey != null && !Boolean.TRUE.equals(perms.get(subKey))) return DENIED;
        return OK;
    }

    /** True when the session may use Pastor's Corner with {@code subKey} (null = the section). */
    public static boolean allowed(HttpServletRequest request, String subKey) {
        return check(request, subKey).allowed();
    }

    /** Which parts this session may use — sent to the page so it shows only what the server allows. */
    public static Map<String, Boolean> access(HttpServletRequest request) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        boolean section = allowed(request, null);
        out.put(SECTION, section);
        for (String k : SUB_KEYS) out.put(k, section && allowed(request, k));
        return out;
    }

    /** For page routes: null = allowed, else the RoleGuard redirect / forward to return. */
    public static String pageGuard(HttpServletRequest request, String subKey) {
        Decision d = check(request, subKey);
        if (d.allowed()) return null;
        return d.status() == 401 ? RoleGuard.REDIRECT_LOGIN : RoleGuard.FORWARD_ACCESS_DENIED;
    }

    /**
     * The login that owns Pastor's Corner records: {@code signup.id} of the signed-in login
     * (staff, or the church login). Every row is filtered by it, so one pastor never reads another
     * pastor's work. Null when the session carries no login id (an old session — sign in again).
     */
    public static Long loginId(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null) return null;
        Object v = s.getAttribute("loginId");
        if (v instanceof Number n) return n.longValue();
        if (v != null) {
            try { return Long.valueOf(String.valueOf(v).trim()); } catch (NumberFormatException ignored) { return null; }
        }
        return null;
    }

    /** The church of the session (never taken from a request parameter). */
    public static String clientId(HttpServletRequest request) {
        return RoleGuard.clientId(request);
    }

    /** True for the church (account-owner) login. */
    public static boolean isChurch(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        return s != null && isChurch(s);
    }

    /** A display name for the owner of new records. */
    public static String displayName(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null) return null;
        String first = s.getAttribute("firstName") == null ? "" : String.valueOf(s.getAttribute("firstName")).trim();
        String last  = s.getAttribute("lastName")  == null ? "" : String.valueOf(s.getAttribute("lastName")).trim();
        String full = (first + " " + last).trim();
        if (!full.isEmpty()) return full;
        Object u = s.getAttribute("username");
        return u == null ? null : String.valueOf(u);
    }

    private static boolean isChurch(HttpSession s) {
        Object v = s.getAttribute("church");
        return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v));
    }

    private static String role(HttpSession s) {
        Object v = s.getAttribute("role");
        return v instanceof String r ? r : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> perms(HttpSession s) {
        Object p = s.getAttribute("privileges");
        if (p == null) return Map.of();
        String json = String.valueOf(p);
        if (json.isBlank() || "null".equals(json)) return Map.of();
        try {
            return new ObjectMapper().readValue(json, Map.class);
        } catch (Exception e) {
            return Map.of();        // unreadable → nothing granted (opt-in)
        }
    }
}
