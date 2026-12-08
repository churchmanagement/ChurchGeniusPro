package com.churchgeniuspro.util;

import java.util.List;
import java.util.Map;

/**
 * The pages a new login's starter Favorites may contain (2026-12-07).
 *
 * <p>The browser decides which of these the person can actually open — it already
 * knows the menu after roles, permissions and the plan have been applied — and sends
 * the ids. The server accepts only ids listed here and uses its own label, address
 * and icon for each, so the call cannot be used to plant an arbitrary link. A
 * favorite never grants access: the pages keep their own guards.
 */
public final class FavoriteDefaults {

    public static final int MAX = 6;

    /** label, href, icon, permission key (only for in-page "route" favorites) */
    public record Page(String pageId, String label, String href, String icon, String perm) { }

    /** In the order a starter list is built from: pastoral, money, children, general. */
    public static final List<Page> PAGES = List.of(
            new Page("pastor/library",        "Sermon Library",   "/pastorsCorner/library", "&#x1F4DA;", null),
            new Page("more/follow-ups",       "Follow-Ups",       "/followups",             "&#x1F4CC;", null),
            new Page("/prayerRequest",        "Prayer Ministry",  "/prayerRequest",         "🙏",        "general.ministry.prayer"),
            new Page("/worshipPlanning",      "Worship Planning", "/worshipPlanning",       "🎵",        "general.ministry.worship"),
            new Page("accounting/income",     "Income",           "/income",                "&#x1F4B5;", null),
            new Page("accounting/expense",    "Expense",          "/expense",               "&#x1F4B3;", null),
            new Page("accounting/bank-sync",  "Bank Sync",        "/bankSync",              "&#x1F3E6;", null),
            new Page("accounting/reports",    "Report",           "/accountingReports",     "&#x1F4CA;", null),
            new Page("/kidsMinistry",         "Kids Ministry",    "/kidsMinistry",          "👧",        "general.ministry.kids"),
            new Page("admin/family",          "Families",         "/viewfamily",            "&#x1F46A;", null),
            new Page("general/events",        "Events",           "/events",                "&#x1F389;", null),
            new Page("general/attendance",    "Attendance",       "/attendance",            "&#x1F4CA;", null));

    private static final Map<String, Page> BY_ID =
            PAGES.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(Page::pageId, p -> p));

    private FavoriteDefaults() { }

    public static Page byId(String pageId) {
        return pageId == null ? null : BY_ID.get(pageId);
    }
}
