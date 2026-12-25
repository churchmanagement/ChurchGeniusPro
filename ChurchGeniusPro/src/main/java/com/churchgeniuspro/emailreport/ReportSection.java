package com.churchgeniuspro.emailreport;

/**
 * Every section a scheduled email report can carry (2026-12-25), with the page it follows.
 *
 * <p>A section is offered to a login only when that login's side menu would show the
 * page — {@code AiAccessPolicy.navAccess} answers that from the page route's own role
 * guard, the page permission with the main-menu rule, and the church's plan. Outreach
 * has its own rule ({@code OutreachAccess}), marked by a null {@link #page()}.
 */
public enum ReportSection {

    // ── Administrative ──────────────────────────────────────────────────────
    FAMILIES        (Part.ADMINISTRATIVE, "Families",              "/viewfamily"),
    MEMBERSHIP      (Part.ADMINISTRATIVE, "Membership Requests",   "/membershipRequests"),
    GROUPS          (Part.ADMINISTRATIVE, "Groups",                "/groups"),
    UNSUBSCRIBED    (Part.ADMINISTRATIVE, "Unsubscribed List",     "/unsubscribed-list"),
    PRIVATE_ACCESS  (Part.ADMINISTRATIVE, "Private Page Access",   "/private-access-settings"),
    AI_ACTIVITY     (Part.ADMINISTRATIVE, "AI Activity",           "/aiActivity"),
    MEETINGS        (Part.ADMINISTRATIVE, "Meetings",              "/meetings"),
    ATTENDANCE      (Part.ADMINISTRATIVE, "Attendance",            "/attendance"),
    EVENTS          (Part.ADMINISTRATIVE, "Events",                "/events"),
    KIDS            (Part.ADMINISTRATIVE, "Kids Ministry",         "/kidsMinistry"),
    SUNDAY_SCHOOL   (Part.ADMINISTRATIVE, "Sunday School",         "/kidsMinistry"),   // same route rule as Kids Ministry
    WORSHIP         (Part.ADMINISTRATIVE, "Worship Planning",      "/worshipPlanning"),
    PRAYER          (Part.ADMINISTRATIVE, "Prayer Ministry",       "/prayerRequest"),
    OUTREACH        (Part.ADMINISTRATIVE, "Outreach & Missions",   null),
    FOLLOW_UPS      (Part.ADMINISTRATIVE, "Follow-ups",            "/followups"),
    VOLUNTEERS      (Part.ADMINISTRATIVE, "Volunteer Assignments", "/volunteers"),
    SAVED_LISTS     (Part.ADMINISTRATIVE, "Saved Lists",           "/savedLists"),
    MINISTRY_REPORT (Part.ADMINISTRATIVE, "Ministry Report",       "/ministryReport"),
    AUTOMATIONS     (Part.ADMINISTRATIVE, "Automations",           "/workflows"),
    SAVED_QUESTIONS (Part.ADMINISTRATIVE, "Saved Genius questions", "/ai-assistant"),
    PASTORS_CORNER  (Part.ADMINISTRATIVE, "Pastor's Corner",       "/pastorsCorner"),

    // ── Accounting ──────────────────────────────────────────────────────────
    INCOME          (Part.ACCOUNTING, "Income",            "/income"),
    EXPENSE         (Part.ACCOUNTING, "Expense",           "/expense"),
    PLEDGES         (Part.ACCOUNTING, "Pledges",           "/pledges"),
    PAYROLL         (Part.ACCOUNTING, "Payroll",           "/payroll"),
    GIVERS          (Part.ACCOUNTING, "Givers",            "/accountingReports"),
    /** Only beside at least one other accounting section, so Outreach alone never opens the accounting part. */
    OUTREACH_SPENDING(Part.ACCOUNTING, "Outreach spending", null);

    public enum Part {
        ADMINISTRATIVE("Administrative"), ACCOUNTING("Accounting");
        private final String label;
        Part(String label) { this.label = label; }
        public String label() { return label; }
    }

    private final Part part;
    private final String label;
    private final String page;

    ReportSection(Part part, String label, String page) {
        this.part = part;
        this.label = label;
        this.page = page;
    }

    public Part part() { return part; }
    public String label() { return label; }
    /** The page path whose access decides this section; null = the Outreach rule. */
    public String page() { return page; }
}
