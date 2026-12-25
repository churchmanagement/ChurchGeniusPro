package com.churchgeniuspro.util;

import java.util.List;

/**
 * Catalog of subscription-gated features: stable key, display label, and the
 * URL prefixes (pages + APIs) enforced by {@code SubscriptionFeatureFilter}.
 *
 * <p>Matching is longest-prefix-wins so specific features (e.g. Scan Check
 * under {@code /api/expense/check-scan}) take precedence over broader ones
 * (Accounting under {@code /api/expense}). Public, token-based pages (event
 * registration, donate, kids check-in kiosk, webhooks) are intentionally NOT
 * listed — enforcement applies to logged-in sessions; public entry points are
 * governed by their own token validity.
 *
 * <p>Features with an empty path list are UI/limit-level controls (hidden by
 * the frontend and enforced in their specific controllers/services).
 */
public final class SubscriptionFeatureCatalog {

    private SubscriptionFeatureCatalog() {}

    /** One gated feature. */
    public record Feature(String key, String label, String group, List<String> pathPrefixes) {}

    /** Paths that must never be gated even though they share a gated prefix. */
    public static final List<String> EXCLUDED_PREFIXES = List.of(
            "/api/plaid/webhook",     // Plaid webhook (signature-verified, no session)
            "/api/prayer/public",     // public prayer wall endpoints
            // Guess It's two public entry points: the big-screen display (identified
            // by a public-link token) and participants joining with a 6-character
            // group code. Both are token-governed and reachable without a session, so
            // they follow the rule above. They are NOT ungoverned: each checks the
            // church's Activity Corner feature itself — the display through
            // PublicLinkResolver, the group endpoints in GuessItGroupController —
            // because "a group can only exist if an admin created it while the
            // feature was on" stops being true the moment a church changes plan.
            "/api/guess-it/public",
            "/api/guess-it/group",
            // The donate page and its endpoints: reachable with a link token and no
            // session, and governed by that token plus the controller's own
            // Online Giving checks, which produce a message a donor can act on
            // rather than this filter's generic refusal.
            "/api/public/donate"
    );

    /** The plans that carry every AI feature by default; every other plan has the AI roadmap features OFF unless a Service Admin ticks them. */
    public static final java.util.Set<String> AI_DEFAULT_ON_PLANS = java.util.Set.of("PRO", "TRIAL");

    /**
     * AI roadmap features (2026-11) that are OFF by default on every plan but PRO and TRIAL. The older AI keys
     * (aiSearch, aiVoice, aiConverse, scanCheck) keep the per-plan settings each plan already has — the seeder
     * never touches them.
     */
    public static final List<String> AI_PRO_ONLY_FEATURES = List.of("aiWrite", "aiActions", "mcp", "workflows", "pastorsCorner");

    /** Every feature in the AI group (for the Service Admin editor's new-plan default). */
    public static List<String> aiFeatureKeys() {
        List<String> out = new java.util.ArrayList<>();
        for (Feature f : FEATURES) if ("AI".equals(f.group())) out.add(f.key());
        return out;
    }

    public static final List<Feature> FEATURES = List.of(
        new Feature("memberPortal",   "Member Portal",          "Portals",    List.of()),
        new Feature("kidsPortal",     "Kids Portal",            "Portals",    List.of()),

        new Feature("accounting",     "Accounting",             "Accounting", List.of(
                "/income", "/expense", "/accountingReports", "/income-report", "/expense-report",
                "/transactions-report", "/tax-report", "/financial-report", "/report-builder", "/fund", "/source",
                "/purpose", "/transactiontype", "/donation-review",
                "/api/income", "/api/expense", "/api/reports", "/api/sources", "/api/donations")),
        new Feature("bankImport",     "Bank Import",            "Accounting", List.of(
                "/bank-import")),
        new Feature("bankSync",       "Bank Sync",              "Accounting", List.of(
                "/bankSync", "/bankSyncVerify", "/plaidReview", "/api/plaid")),
        new Feature("pledges",        "Pledges",                "Accounting", List.of(
                "/pledges", "/api/pledges")),
        new Feature("payroll",        "Payroll",                "Accounting", List.of(
                "/payroll", "/api/payroll")),
        // Online giving: the public /donate/{token} page stays reachable for link
        // validity, but new giving pages can't be published and payment intents
        // are refused (both checked in their controllers), so no new donations
        // can be accepted. Historical donations are always preserved.
        // Online giving: the public /donate/{token} page stays reachable for link
        // validity (its endpoints are excluded above), but the church's own Stripe
        // configuration screen is gated, so a plan without the feature cannot put
        // keys in place, publish a giving page, or accept a payment.
        new Feature("onlineGiving",   "Online Giving",          "Accounting", List.of(
                "/stripeIntegration", "/api/stripe-settings")),

        new Feature("eventCheckin",   "Event Check-ins",        "Check-ins",  List.of(
                "/event-checkin-admin", "/api/event-checkin")),
        new Feature("kidsCheckin",    "Kids Check-ins",         "Check-ins",  List.of(
                "/pickup-dashboard", "/api/kids-ministry/checkins", "/api/kids-ministry/checkin-cid")),

        // Scheduled staff email reports (2026-12-25): the settings page and its API. On for every plan unless a
        // Service Admin unticks it; sending also needs the platform switch (EmailReportSettingsService).
        new Feature("emailReports",   "Email Reports",          "Communication", List.of(
                "/emailReports", "/api/email-reports")),
        new Feature("volunteers",     "Volunteer Scheduling",   "Ministry",   List.of(
                "/event-volunteers", "/volunteers")),
        new Feature("worship",        "Worship Planning",       "Ministry",   List.of(
                "/worshipPlanning", "/memberWorship", "/worshipCharts", "/sundaySchool", "/api/worship")),
        new Feature("eventRegistration", "Event Registration",  "Ministry",   List.of(
                "/event", "/events", "/event-details", "/eventcalendar", "/api/events")),
        new Feature("attendance",     "Attendance",             "Ministry",   List.of(
                "/attendance", "/api/attendance")),
        new Feature("groups",         "Groups",                 "Ministry",   List.of(
                "/groups", "/api/groups")),
        new Feature("kidsMinistry",   "Kids Ministry",          "Ministry",   List.of(
                "/ministry", "/kidsMinistry", "/kidsMinistryPage", "/api/kids-ministry")),
        new Feature("prayer",         "Prayer Ministry",        "Ministry",   List.of(
                "/prayerRequest", "/viewPrayerRequest", "/api/prayer")),

        new Feature("privatePages",   "Private Page Access",    "Admin",      List.of(
                "/private-access-settings")),
        new Feature("composeEmail",   "Compose Emails",         "Communication", List.of(
                "/notifyEmail", "/api/ai/email")),
        new Feature("reminders",      "Reminders",              "Communication", List.of(
                "/reminders", "/eventReminders", "/autoReminders", "/oneReminders", "/api/reminders")),
        new Feature("certificates",   "Certificates",           "More",       List.of(
                "/certificates", "/api/certificates")),
        new Feature("publicScreens",  "Public Screens",         "More",       List.of(
                "/publicScreens", "/api/public-screens")),
        new Feature("followUps",      "Follow-ups",             "More",       List.of(
                "/followups", "/api/followups", "/api/care-list")),
        new Feature("songbook",       "Song Book Access",       "More",       List.of(
                "/songbook", "/admin/songbook-access", "/api/songbook")),
        // Activity Corner — Guess It. The /guessIt page is listed even though it is
        // also used as a public big-screen display: SubscriptionFeatureFilter passes
        // anonymous requests through, so the display keeps working while a signed-in
        // user on a plan without the feature is refused.
        new Feature("activityCorner", "Activity Corner",        "More",       List.of(
                "/guessIt", "/api/guess-it")),
        new Feature("ntag",           "Customize NTag",         "Admin",      List.of(
                "/ntagAccess", "/api/ntag", "/api/ntag-landing")),

        // Saved Lists (AI Phase 1) are saved AI-Search filters, so they share the AI Search feature.
        // 2026-11-11: the Genius Assistant full-page view (/ai-assistant) is the text assistant, so it follows
        // AI Type too — a plan without it (Free) gets neither the page nor the menu link (navAccess reads this).
        new Feature("aiSearch",       "AI Type (Search)",       "AI",         List.of(
                "/api/ai-search", "/savedLists", "/ai-assistant")),
        new Feature("aiVoice",        "AI Voice",               "AI",         List.of(
                "/api/voice")),
        // The Help Center's conversational assistant is the same gpt-4o-mini call as Converse
        // (AI Phase 0: it was the only text LLM endpoint outside plan gating).
        new Feature("aiConverse",     "AI Converse",            "AI",         List.of(
                "/api/ai-assist", "/api/help/assist")),
        // AI Phase 3 (2026-11-04): writing drafts in the e-mail / SMS composers and describe-to-build on the Event form.
        // Returns text or form JSON only — never sends anything.
        new Feature("aiWrite",        "AI Writing",             "AI",         List.of(
                "/api/ai/write", "/api/ai/forms")),
        // AI Phase 4 (2026-11-05): the action agent's confirm/reject/list endpoints (proposals are made through
        // /api/ai-search and checked against this feature in code). PRO/TRIAL only.
        new Feature("aiActions",      "AI Actions",             "AI",         List.of(
                "/api/ai/actions")),
        // AI Phase 5 (2026-11-05): personal access tokens for external AI tools (Claude Desktop, ChatGPT …) talking to
        // /mcp. The token endpoint itself is outside /api and checks the feature in code; this gates the token pages.
        new Feature("mcp",            "External AI (MCP)",      "AI",         List.of(
                "/api/tokens")),
        // AI Phase 6 (2026-11-05): trigger → condition → action automations (engine + page). PRO/TRIAL only.
        new Feature("workflows",      "Automations",            "AI",         List.of(
                "/api/workflows")),
        // Pastor's Corner (2026-12-02): sermon preparation and ministry workspace — page + every /api/pastor
        // endpoint. On by default for Pro and Trial only (user decision 1); a Service Admin can tick it per plan.
        new Feature("pastorsCorner",  "Pastor's Corner",        "AI",         List.of(
                "/pastorsCorner", "/api/pastor")),
        // Every gpt-4o vision call: checks on Expense AND Income, bank-statement scans, membership-form
        // and kids-form extraction (AI Phase 0: the last four were outside plan gating).
        new Feature("scanCheck",      "Scan Check",             "AI",         List.of(
                "/api/expense/check-scan", "/api/expense/check-parse", "/api/income/check-scan",
                "/api/bank-import/scan", "/api/bank-import/scan-parse", "/api/family/scan-extract", "/api/kids-ministry/child-scan-extract"))
    );

    /**
     * Returns the feature key gating {@code path}, or {@code null} when the
     * path is not subscription-gated. Longest matching prefix wins.
     */
    public static String keyForPath(String path) {
        if (path == null) return null;
        for (String ex : EXCLUDED_PREFIXES) {
            if (matches(path, ex)) return null;
        }
        String bestKey = null;
        int bestLen = -1;
        for (Feature f : FEATURES) {
            for (String prefix : f.pathPrefixes()) {
                if (matches(path, prefix) && prefix.length() > bestLen) {
                    bestKey = f.key();
                    bestLen = prefix.length();
                }
            }
        }
        return bestKey;
    }

    private static boolean matches(String path, String prefix) {
        return path.equals(prefix)
                || path.startsWith(prefix + "/")
                || path.equals(prefix + ".html");
    }
}
