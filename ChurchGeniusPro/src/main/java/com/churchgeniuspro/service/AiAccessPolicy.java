package com.churchgeniuspro.service;

import com.churchgeniuspro.util.RoleGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;

/**
 * What the AI Search may answer for the current session — decided once per request,
 * server-side, from the session alone (never from the question or the request body).
 *
 * <p>The AI Search is an alternative front door to pages the user could open anyway, so
 * each module is gated by <b>the same rule as that module's page</b>: the page's role
 * guard plus its page-permission key (alias-aware, exactly like
 * {@link RoleGuard#requirePagePermission}), plus the church's subscription feature for
 * the module — the subscription filter only gates URLs, and the AI endpoint's URL is
 * not the module's. When the rule is unclear the answer is "no": Kids Portal sessions
 * get nothing; Member-portal sessions get a module only when its {@code member.*} key
 * is explicitly {@code true} (the member nav shows a tab on the same condition);
 * church-owner sessions are denied the modules whose pages deny them.
 *
 * <p>This is the one place AI permission rules live, so {@code AiSearchService} and
 * {@code AiDataSearchService} cannot drift apart again (the previous copies checked
 * keys that are no longer in the permission tree and so never denied anyone).
 */
@Service
public class AiAccessPolicy {

    /**
     * Resolved access for one request. All data flags are false for a Kids Portal session.
     * Each flag is one module, named after the page whose rule it mirrors (Phase B, 2026-10-21):
     * <ul>
     *   <li>members — /viewfamily: SuperAdmin/Admin/Accountant + admin.family; Member portal: member.directory explicitly true</li>
     *   <li>incomeRecords / expenseRecords / reports — /income, /expense, the report pages: SuperAdmin/Admin/Accountant +
     *       accounting.income / accounting.expense / accounting.reports + plan "accounting"</li>
     *   <li>volunteers — /volunteers: SuperAdmin/Admin/User + general.volunteers + plan "volunteers"</li>
     *   <li>meetings — /meetings: staff roles + general.meetings; Member portal DENIED (no member key exists for meetings)</li>
     *   <li>prayer — /prayerRequest: SuperAdmin/Admin/User + general.ministry.prayer (alias general.prayer honoured) + plan "prayer"</li>
     *   <li>followUps — /followups: SuperAdmin/Admin/User + more.followups + plan "followUps"; only SuperAdmin/Admin see
     *       everyone's items ({@code followUpsAll}), others their own (the page's rule)</li>
     *   <li>events — /events: staff roles + general.events (the page carries no plan feature)</li>
     *   <li>reminders — /eventReminders: SuperAdmin/Admin/User + general.reminders + plan "reminders"</li>
     *   <li>pledges — /pledges: SuperAdmin/Admin/Accountant + accounting.pledges + plan "pledges"</li>
     *   <li>meetingsEdit — POST /api/meetings: meetings + general.meetings.edit (Phase E meeting creation)</li>
     *   <li>kidsMinistry — /kidsMinistry: SuperAdmin/Admin/User + general.ministry.kids + plan "kidsMinistry"</li>
     *   <li>publicLinks — /publicScreens: SuperAdmin/Admin/User + more.publicscreens + plan "publicScreens"</li>
     * </ul>
     */
    public record AiAccess(String role, String username, boolean church, boolean member, boolean kids,
                           boolean members, boolean incomeRecords, boolean expenseRecords, boolean reports,
                           boolean volunteers, boolean meetings, boolean meetingsEdit, boolean prayer, boolean followUps, boolean followUpsAll,
                           boolean events, boolean reminders, boolean pledges, boolean kidsMinistry, boolean publicLinks,
                           Set<String> pages) {
        /** Any finance data at all (used for the generic denial wording). */
        public boolean anyFinance() { return incomeRecords || expenseRecords || reports; }
        /** True when the session may open this catalogue page (Phase D navigation). */
        public boolean canOpen(String url) { return pages != null && pages.contains(url); }
        /** Nothing may be answered except navigation/how-to. */
        public static AiAccess none(String role) {
            return new AiAccess(role, "", false, false, true, false, false, false, false, false,
                                false, false, false, false, false, false, false, false, false, false, Set.of());
        }
        /** Phase A shape (members / finance / volunteers only) — used by tests and the legacy intents. */
        public static AiAccess of(String role, boolean church, boolean member, boolean kids, boolean members,
                                  boolean incomeRecords, boolean expenseRecords, boolean reports, boolean volunteers) {
            return new AiAccess(role, "", church, member, kids, members, incomeRecords, expenseRecords, reports, volunteers,
                                false, false, false, false, false, false, false, false, false, false, Set.of());
        }
    }

    private static final Set<String> FINANCE_ROLES = Set.of("SuperAdmin", "Admin", "Accountant");
    private static final Set<String> MEMBER_PAGE_ROLES = Set.of("SuperAdmin", "Admin", "Accountant");   // /viewfamily
    private static final Set<String> VOLUNTEER_ROLES = Set.of("SuperAdmin", "Admin", "User");          // /volunteers
    private static final Set<String> ADMIN_OR_USER = Set.of("SuperAdmin", "Admin", "User");            // requireAdminOrUser pages
    private static final Set<String> STAFF_ROLES = Set.of("SuperAdmin", "Admin", "Accountant", "User"); // requireAuth / requireStaffOrMember pages
    private static final Set<String> ADMINS = Set.of("SuperAdmin", "Admin");

    private final SubscriptionService subscriptions;   // null in unit tests → features assumed enabled

    @Autowired
    public AiAccessPolicy(SubscriptionService subscriptions) { this.subscriptions = subscriptions; }

    public AiAccessPolicy() { this(null); }

    public AiAccess resolve(HttpServletRequest req, String clientId) {
        HttpSession s = req == null ? null : req.getSession(false);
        if (s == null) return AiAccess.none("");
        String role = s.getAttribute("role") == null ? "" : String.valueOf(s.getAttribute("role"));
        boolean member = "Member".equals(role) && s.getAttribute("memberId") != null;
        if (RoleGuard.isKidsPortalSession(s)) return AiAccess.none(role);
        if (isTemporaryAccess(s)) return AiAccess.none(role);      // S1 (AI Phase 0): badge/code sessions get no AI data
        Object ch = s.getAttribute("church");
        boolean church = Boolean.TRUE.equals(ch) || "true".equalsIgnoreCase(String.valueOf(ch));
        if (!member && s.getAttribute("username") == null) return AiAccess.none(role);

        String username = s.getAttribute("username") == null ? "" : String.valueOf(s.getAttribute("username"));
        if (member) {
            // Member portal: only the Directory tab shows other members; no finance, no
            // volunteer administration, and (decision 1, 2026-10-21) no meetings — the
            // page admits members by role but no member.* key governs it. Explicit true,
            // like the member nav.
            boolean dir = memberKeyTrue(s, "member.directory");
            return new AiAccess(role, username, false, true, false, dir, false, false, false, false,
                                false, false, false, false, false, false, false, false, false, false, openable(req, s, clientId, role, true, false));
        }
        if (church) {
            // The church-owner login cannot open /income, /viewfamily, /volunteers, /prayerRequest,
            // /followups … (their role guards deny it) — the AI mirrors those pages.
            return new AiAccess(role, username, true, false, false, false, false, false, false, false,
                                false, false, false, false, false, false, false, false, false, false, openable(req, s, clientId, role, false, true));
        }
        boolean fin = FINANCE_ROLES.contains(role) && feature(clientId, "accounting");
        // AI Phase 5: a token-backed session (external MCP client) carries scopes; without "giving" the
        // principal has no finance access at all, whatever the owner's own permissions say.
        java.util.Set<String> tokenScopes = com.churchgeniuspro.mcp.TokenSession.scopes(s);
        boolean givingScope = tokenScopes == null || tokenScopes.contains("giving");
        fin = fin && givingScope;
        boolean members        = MEMBER_PAGE_ROLES.contains(role) && page(req, "admin.family");
        boolean incomeRecords  = fin && page(req, "accounting.income");
        boolean expenseRecords = fin && page(req, "accounting.expense");
        boolean reports        = fin && page(req, "accounting.reports");
        boolean volunteers     = VOLUNTEER_ROLES.contains(role) && page(req, "general.volunteers") && feature(clientId, "volunteers");
        boolean meetings       = STAFF_ROLES.contains(role) && page(req, "general.meetings");
        // Creating a meeting = the POST /api/meetings guard: the page rule above plus the
        // granular general.meetings.edit permission (Phase E).
        boolean meetingsEdit   = meetings && RoleGuard.requirePermission(req, "general.meetings.edit") == null;
        boolean prayer         = ADMIN_OR_USER.contains(role) && page(req, "general.ministry.prayer") && feature(clientId, "prayer");
        boolean followUps      = ADMIN_OR_USER.contains(role) && page(req, "more.followups") && feature(clientId, "followUps");
        boolean events         = STAFF_ROLES.contains(role) && page(req, "general.events");
        boolean reminders      = ADMIN_OR_USER.contains(role) && page(req, "general.reminders") && feature(clientId, "reminders");
        boolean pledges        = givingScope && FINANCE_ROLES.contains(role) && page(req, "accounting.pledges") && feature(clientId, "pledges");
        boolean kidsMinistry   = ADMIN_OR_USER.contains(role) && page(req, "general.ministry.kids") && feature(clientId, "kidsMinistry");
        boolean publicLinks    = ADMIN_OR_USER.contains(role) && page(req, "more.publicscreens") && feature(clientId, "publicScreens");
        return new AiAccess(role, username, false, false, false, members, incomeRecords, expenseRecords, reports, volunteers,
                            meetings, meetingsEdit, prayer, followUps, followUps && ADMINS.contains(role), events, reminders, pledges, kidsMinistry, publicLinks,
                            openable(req, s, clientId, role, false, false));
    }

    /**
     * Access to the two modules the cross-referenced questions add (AI Search Phase 1, 2026-10-31).
     * Kept out of {@link AiAccess} so its positional constructor (used across the tests) stays as it is;
     * the rules live here, next to the others, so there is still one place for AI permissions.
     * <ul>
     *   <li>attendance — /attendance: SuperAdmin/Admin/User + general.attendance + plan "attendance"</li>
     *   <li>groups — /groups: SuperAdmin/Admin (requireAdmin) + admin.groups + plan "groups"</li>
     * </ul>
     * Member-portal, church-owner and Kids Portal sessions get neither: cross-referenced answers are
     * staff answers about the whole church.
     */
    public record CrossAccess(boolean attendance, boolean groups) {
        public static CrossAccess none() { return new CrossAccess(false, false); }
    }

    public CrossAccess crossAccess(HttpServletRequest req, String clientId) {
        HttpSession s = req == null ? null : req.getSession(false);
        if (s == null || s.getAttribute("username") == null) return CrossAccess.none();
        if (RoleGuard.isKidsPortalSession(s)) return CrossAccess.none();
        if (isTemporaryAccess(s)) return CrossAccess.none();
        String role = s.getAttribute("role") == null ? "" : String.valueOf(s.getAttribute("role"));
        if ("Member".equals(role)) return CrossAccess.none();
        Object ch = s.getAttribute("church");
        if (Boolean.TRUE.equals(ch) || "true".equalsIgnoreCase(String.valueOf(ch))) return CrossAccess.none();
        boolean attendance = ADMIN_OR_USER.contains(role) && page(req, "general.attendance") && feature(clientId, "attendance");
        boolean groups     = ADMINS.contains(role) && page(req, "admin.groups") && feature(clientId, "groups");
        return new CrossAccess(attendance, groups);
    }

    /**
     * The catalogue pages this session may open — each page's own route rule (role guard,
     * alias-aware page key, member tab key or opt-in key) plus the plan feature the
     * subscription filter would apply to its path. Evaluated once per request.
     */
    private Set<String> openable(HttpServletRequest req, HttpSession s, String clientId, String role, boolean member, boolean church) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (AiNavigationCatalog.Page p : AiNavigationCatalog.PAGES) {
            AiNavigationCatalog.Rule r = p.rule();
            boolean ok;
            if (r.optInKey() != null && (r.optInKey().equals("pastor") || r.optInKey().startsWith("pastor."))) {
                // Pastor's Corner: its own opt-in rule (explicit true for staff; never members). 2026-12-02
                ok = com.churchgeniuspro.pastor.PastorAccess.allowed(req, r.optInKey().equals("pastor") ? null : r.optInKey());
            } else if (r.optInKey() != null) {
                ok = RoleGuard.featureAllowed(req, r.optInKey());
            } else if (member) {
                ok = r.memberKey() != null && memberKeyTrue(s, r.memberKey());
            } else if (church) {
                ok = r.church();
            } else {
                ok = r.roles().contains(role) && (r.pageKey() == null || page(req, r.pageKey()));
            }
            if (!ok) continue;
            String path = p.url(); int cut = path.indexOf('?'); if (cut > 0) path = path.substring(0, cut); cut = path.indexOf('#'); if (cut > 0) path = path.substring(0, cut);
            String featureKey = com.churchgeniuspro.util.SubscriptionFeatureCatalog.keyForPath(path);
            if (featureKey != null && !feature(clientId, featureKey)) continue;
            out.add(p.url());
        }
        return out;
    }

    /**
     * Side-menu access for a STAFF session (2026-11-06): every catalogue page path → whether this
     * login may open it, decided by the same rule as {@link #openable} (the route's role guard,
     * the alias-aware page key with the main-menu rule, the plan feature). session.js hides the
     * menu links the server would refuse, so the menu never offers a page that answers Access
     * Denied. Member Portal tabs are not included (the member menu has its own keys). Empty for
     * member, church, Kids Portal, temporary-access and NTAG sessions — their menus are built
     * from their own lists. The backend checks stay in the page controllers; this only mirrors them.
     */
    public java.util.Map<String, Boolean> navAccess(HttpServletRequest req, String clientId) {
        java.util.Map<String, Boolean> out = new java.util.TreeMap<>();
        HttpSession s = req == null ? null : req.getSession(false);
        if (s == null || s.getAttribute("username") == null) return out;
        if (RoleGuard.isKidsPortalSession(s) || isTemporaryAccess(s) || s.getAttribute("ntagCredId") != null) return out;
        String role = s.getAttribute("role") == null ? "" : String.valueOf(s.getAttribute("role"));
        if ("Member".equals(role)) return out;
        Object ch = s.getAttribute("church");
        if (Boolean.TRUE.equals(ch) || "true".equalsIgnoreCase(String.valueOf(ch))) return out;
        if (com.churchgeniuspro.mcp.TokenSession.scopes(s) != null) return out;
        java.util.Set<String> open = openable(req, s, clientId, role, false, false);
        for (AiNavigationCatalog.Page p : AiNavigationCatalog.PAGES) {
            if (p.rule().memberKey() != null) continue;
            String path = p.url(); int cut = path.indexOf('?'); if (cut > 0) path = path.substring(0, cut);
            cut = path.indexOf('#'); if (cut > 0) path = path.substring(0, cut);
            out.merge(path, open.contains(p.url()), Boolean::logicalOr);
        }
        // MY PROFILE (Family, Contributions, Groups, Classes, Volunteer, Directory) opens tabs of
        // /memberHome. That route admits a staff login unless its 'member' key is unticked
        // (MembershipFormController.memberHomePage), and the portal APIs match the staff login to
        // its own member record by e-mail (MemberSessionResolver). Same rule here; the individual
        // tabs stay governed by the member.* keys in session.js applyMemberNavSections.
        out.put("/memberHome", page(req, "member"));
        return out;
    }

    private static boolean page(HttpServletRequest req, String key) {
        return RoleGuard.requirePagePermission(req, key) == null;
    }

    @SuppressWarnings("unchecked")
    private static boolean memberKeyTrue(HttpSession s, String key) {
        com.churchgeniuspro.service.PermissionRefresher.refreshIfStale(s);
        Object priv = s.getAttribute("memberPrivileges");
        if (priv == null) return false;
        try {
            java.util.Map<String, Object> map = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(String.valueOf(priv), java.util.Map.class);
            if (Boolean.TRUE.equals(map.get(key))) return true;
            String prefix = key + ".";
            return map.entrySet().stream().anyMatch(e -> e.getKey().startsWith(prefix) && Boolean.TRUE.equals(e.getValue()));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * A temporary-access (badge / code) session: role {@code User} with a privileges JSON built from
     * the 7-page {@code TemporaryAccessService.PAGE_CATALOG}. Until AI Phase 0 the AI keys were simply
     * missing from that JSON, which {@code RoleGuard} reads as <em>allowed</em> for staff — so a
     * badge holder could ask the AI for members and giving. Now such a session gets nothing from the AI.
     */
    public static boolean isTemporaryAccess(HttpSession s) {
        return s != null && s.getAttribute("tempAccessId") != null;
    }

    public boolean feature(String clientId, String featureKey) {
        if (subscriptions == null) return true;           // unit tests: no subscription service wired
        if (clientId == null || clientId.isBlank()) return false;   // no tenant → no feature (AI Phase 0: was fail-open)
        try { return subscriptions.isFeatureEnabled(clientId, featureKey); }
        catch (RuntimeException e) { return false; }   // unclear → deny
    }

    /** Lower-cased role, for callers that want to branch on it without null checks. */
    public static String roleLc(AiAccess a) { return a == null || a.role() == null ? "" : a.role().toLowerCase(Locale.ROOT); }
}
