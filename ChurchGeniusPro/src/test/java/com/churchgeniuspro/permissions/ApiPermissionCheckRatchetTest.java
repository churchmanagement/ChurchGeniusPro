package com.churchgeniuspro.permissions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Architecture ratchet — permissions govern PAGES, MENUS and BUTTONS, not data APIs.
 *
 * <p>Decision of 2026-09-29: no {@code /api/**} endpoint gains a permission check.
 * The write-side checks that already exist stay because they exist; this test
 * records how many {@code requirePermission} / {@code requireMemberPermission}
 * calls each controller file has and fails when a file gains one. Page routes
 * (those that {@code forward:}) are expected to move to {@code requirePagePermission},
 * which is not counted, so converting a page route lowers a file's count — that is
 * fine and the baseline can then be lowered too.
 *
 * <p>To add a check deliberately (e.g. a new endpoint approved as an exception),
 * raise that file's ceiling here with a comment saying why.
 */
@DisplayName("Architecture — data APIs must not gain permission checks")
class ApiPermissionCheckRatchetTest {

    // requireFeature (2026-10-01) is the opt-in check for Ticketing and the AI
    // Assistant. It is counted here too, so adding it to any other API is caught.
    private static final Pattern CHECK = Pattern.compile(
            "\\bRoleGuard\\.(requirePermission|requireMemberPermission|requireFeature)\\s*\\(");

    /** Counts as of 2026-09-29 (Phase 1). A file absent here has a ceiling of 0. */
    // Ratcheted DOWN in Phase 2: every page route now uses requirePagePermission, so the
    // remaining counts are API/data checks (plus the two member.worship page checks in
    // HomeController that were deliberately left on requireMemberPermission).
    private static final Map<String, Integer> BASELINE = new TreeMap<>(Map.ofEntries(
        Map.entry("bankimport/BankImportController.java", 4),
        Map.entry("controller/AttendanceController.java", 1),
        Map.entry("controller/CheckScanController.java", 5),
        Map.entry("controller/ChurchEventController.java", 7),
        Map.entry("controller/EventCalendarController.java", 1),
        Map.entry("controller/EventEmailTemplateController.java", 1),
        Map.entry("controller/EventRegistrationReminderController.java", 3),
        Map.entry("controller/ExpenseCheckController.java", 4),
        Map.entry("controller/ExpenseController.java", 4),
        Map.entry("controller/FamilyController.java", 11),
        Map.entry("controller/FavoritesController.java", 1),
        // 2026-12-07: merging two people removes one of them, so it asks for the same admin.family.delete
        // key that FamilyController's delete endpoints already check (one shared gate() for all three endpoints).
        Map.entry("controller/MemberMergeController.java", 1),
        // 2026-12-08: chord charts hold song lyrics, so the page and its API use the exact /worshipPlanning
        // chain, including member.worship for a Member Portal login (one shared deny() for all of them).
        Map.entry("controller/WorshipChartController.java", 1),
        Map.entry("controller/FilesController.java", 2),
        Map.entry("controller/GroupController.java", 3),
        Map.entry("controller/HelpController.java", 1),            // POST /api/help/search — AI Assistant feature gate (2026-10-21, AI Search Phase A)
        Map.entry("controller/HomeController.java", 2),
        Map.entry("controller/IncomeController.java", 4),
        Map.entry("controller/MeetingController.java", 4),
        Map.entry("controller/MeetingTemplateController.java", 1),
        Map.entry("controller/MeetingTypeController.java", 1),
        // 4 → 5 (2026-10-14, approved): DELETE /api/membership-requests/{id} checks admin.membership.delete
        // in addition to the Admin/Church role — a destructive action, gated exactly like admin.family.delete.
        // 5 → 6 (2026-10-29, security audit): the member Directory and "email selected members"
        // honour member.directory for Member Portal logins (one shared directoryDeny helper) —
        // the API listed every member's details even when the church had switched Directory off.
        Map.entry("controller/MembershipFormController.java", 6),
        Map.entry("controller/MembershipPrintController.java", 1),
        Map.entry("controller/NotifyEmailController.java", 2),
        Map.entry("controller/PledgeController.java", 6),
        Map.entry("controller/PrayerRequestController.java", 1),
        Map.entry("controller/PublicScreensController.java", 1),
        Map.entry("controller/ReminderApiController.java", 1),
        Map.entry("controller/SundaySchoolController.java", 1),
        Map.entry("controller/UnsubscribeController.java", 3),
        Map.entry("controller/WorshipPlanningController.java", 2),
        Map.entry("service/AiDataSearchService.java", 2),
        // AI Search Phase E (approved 2026-10-22): AiAccessPolicy.meetingsEdit mirrors the guard POST
        // /api/meetings already applies (general.meetings.edit) so the AI creates a meeting only for a
        // login the Meetings page itself would let create one. Same check, same key — no new policy.
        Map.entry("service/AiAccessPolicy.java", 1),
        // ── Approved exception (user request, 2026-10-01): Ticketing and the AI Assistant
        // are to be enforced "on the backend/API as well, so hiding the menu item is not
        // the only protection". These are the only requireFeature call sites:
        Map.entry("controller/SupportTicketController.java", 3),   // /tickets page, /ai-assistant page, deny() for every /api/tickets/* call
        Map.entry("controller/AiSearchController.java", 2),        // POST /api/ai-search + GET /api/ai-search/nav (AI feature gate, Phase D 2026-10-22)
        // ── Approved exception (user decision, 2026-10-06): POST /api/donations/review-status
        // changes the review status of financial donation records, so in addition to the
        // Accountant/Admin role and own-church scoping it requires the accounting.donation
        // permission — an Accountant/Admin with Donation switched off cannot call it
        // directly. This one write endpoint only; GET /api/donations and every other
        // donation API stay role-only per the 2026-09-29 rule (DonationController: 0).
        Map.entry("controller/DonationReviewController.java", 1),
        // 2026-10-13 approved exception (Donation Review accounting, decision 5): the
        // endpoints that POST reviewed donations to Income/Expense and that save the
        // church's Donation Settings check `accounting.donation` in addition to the
        // Accountant/Admin role and own-church scoping — they change financial records,
        // the same reasoning as review-status above. Each file has ONE shared gate
        // helper. GET /api/donations and the other donation reads stay role-only.
        Map.entry("controller/DonationPostingController.java", 1),
        Map.entry("controller/DonationSettingsController.java", 1),
        Map.entry("controller/AiDataSearchController.java", 2),    // POST /api/ai-search/data + POST /api/ai-search/confirm (AI feature gate, Phase E 2026-10-22)
        Map.entry("controller/VoiceCommandController.java", 1),    // POST /api/ai-assist
        Map.entry("service/AiSavedQuestionService.java", 1),       // saved questions of the Genius Assistant: the same AI Assistant feature gate as the assistant itself (2026-12-08)
        Map.entry("controller/AiPeopleFilterController.java", 1),  // /api/ai-search/filter + saved-lists share one gate() — AI Assistant feature gate (AI Phase 1, 2026-11-04)
        Map.entry("controller/AiWritingController.java", 1),       // /api/ai/write + /api/ai/forms share one gate() — AI Assistant feature gate (AI Phase 3, 2026-11-04)
        Map.entry("ai/action/AiFinanceTools.java", 2),              // create_income / create_expense mirror POST /api/income|expense's accounting.*.edit guard (guided AI Search, 2026-11-08)
        Map.entry("ai/action/AiGroupTools.java", 1),                // create_group / add_group_person mirror the Groups page's admin.groups.edit guard (guided Genius Assistant, 2026-11-11)
        Map.entry("ai/action/AiPledgeTools.java", 1),               // create_pledge_campaign mirrors POST /api/pledges/campaigns' accounting.pledges.edit guard (2026-11-11)
        Map.entry("ai/guided/AiGuidedEmailService.java", 1),        // composing an e-mail in Genius Assistant = the Email page's general.email rule (2026-11-11)
        Map.entry("controller/AiEmailComposeController.java", 1),   // POST /api/ai/email/send — AI Assistant feature gate before the Email page rule (2026-11-11)
        Map.entry("ai/action/AiTools.java", 1),                     // add_group_member mirrors POST /api/groups/{id}/members' admin.groups.edit guard (AI Phase 4, 2026-11-05)
        Map.entry("controller/ApiTokenController.java", 1),         // /api/tokens* share one gate() — AI Assistant feature gate (AI Phase 5, 2026-11-05)
        Map.entry("workflow/WorkflowController.java", 1)             // POST /api/workflows/draft — AI Assistant feature gate for the one model call (AI Phase 6, 2026-11-05)
    ));

    @Test
    @DisplayName("no controller gains a requirePermission / requireMemberPermission call")
    void noFileGainsPermissionChecks() throws IOException {
        Path root = Paths.get("src/main/java/com/churchgeniuspro");
        Map<String, Integer> counts = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith("util/RoleGuard")) continue;          // the definitions
                Matcher m = CHECK.matcher(Files.readString(p));
                int n = 0; while (m.find()) n++;
                if (n > 0) counts.put(rel, n);
            }
        }
        List<String> over = new ArrayList<>();
        counts.forEach((file, n) -> {
            int allowed = BASELINE.getOrDefault(file, 0);
            if (n > allowed) over.add(file + ": " + n + " permission checks (ceiling " + allowed + ")");
        });
        assertThat(over)
            .as("Permissions control pages, menus and buttons — not data APIs. A page route should use "
              + "RoleGuard.requirePagePermission; an API endpoint should not gain a permission check. "
              + "If a new check is a deliberate, approved exception, raise that file's ceiling in BASELINE "
              + "with a comment saying why.")
            .isEmpty();
    }
}
