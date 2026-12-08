package com.churchgeniuspro.care;

import com.churchgeniuspro.care.CareListService.Access;
import com.churchgeniuspro.controller.CareListController;
import com.churchgeniuspro.hibernate.CareListSubscription;
import com.churchgeniuspro.hibernate.MemberEngagementSnapshot;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.repository.CareListSubscriptionRepository;
import com.churchgeniuspro.repository.MemberEngagementSnapshotRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.PermissionApiCatalog;
import com.churchgeniuspro.util.SubscriptionFeatureCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 13 (2026-12-08): the weekly care list — rules, access, the Monday email, the pages. */
@DisplayName("Phase 13 — weekly care list")
class CareListPhase13Test {

    static final LocalDate MON = LocalDate.of(2026, 12, 7);   // a Monday

    private static MemberEngagementSnapshot snap(int id, int att90, LocalDate last, int g90, int g365, int prior) {
        MemberEngagementSnapshot s = new MemberEngagementSnapshot();
        s.setMemberId(id); s.setAttendance90(att90); s.setLastAttended(last);
        s.setGifts90(g90); s.setGifts365(g365); s.setGiftsPrior365(prior); s.setSignal("WATCH");
        return s;
    }

    @Test
    @DisplayName("missed lately: regular attenders (3+ days in 90) away 21 days or more; longest away first; live members only")
    void missedRule() {
        Map<Integer, String> names = Map.of(1, "Ann Lee", 2, "Bob Ray", 3, "Cara Fox", 4, "Dan Fox", 6, "Fay Hill");
        List<MemberEngagementSnapshot> rows = List.of(
                snap(1, 8, MON.minusDays(21), 0, 0, 0),     // exactly three weeks → listed
                snap(2, 8, MON.minusDays(20), 0, 0, 0),     // came within three weeks → not listed
                snap(3, 2, MON.minusDays(60), 0, 0, 0),     // not a regular → not listed
                snap(4, 5, MON.minusDays(45), 0, 0, 0),     // listed, and first (longest away)
                snap(5, 9, MON.minusDays(45), 0, 0, 0),     // no longer a live member → not listed
                snap(6, 0, null, 0, 0, 0));                 // never checked in → not listed
        List<Map<String, Object>> out = CareListService.missed(rows, names, Set.of(4L), MON);
        assertThat(out).extracting(m -> m.get("name")).containsExactly("Dan Fox", "Ann Lee");
        assertThat(out.get(0)).containsEntry("followUpOpen", true);
        assertThat(out.get(1)).containsEntry("followUpOpen", false);
        assertThat((String) out.get(1).get("reason")).contains("Nov 16").contains("3 weeks ago").contains("8 times");
    }

    @Test
    @DisplayName("giving changed: presence of gifts only — the row never carries an amount, a count or a date")
    void givingRule() {
        Map<Integer, String> names = Map.of(1, "Ann Lee", 2, "Bob Ray", 3, "Cara Fox", 4, "Dan Fox");
        List<MemberEngagementSnapshot> rows = List.of(
                snap(1, 0, null, 0, 6, 0),      // gave this year, nothing in 90 days → listed
                snap(2, 0, null, 2, 9, 9),      // still giving → not listed
                snap(3, 0, null, 0, 0, 4),      // gave the year before only → listed
                snap(4, 0, null, 0, 0, 0));     // never gave → not listed
        List<Map<String, Object>> out = CareListService.giving(rows, names, Set.of());
        assertThat(out).extracting(m -> m.get("name")).containsExactly("Ann Lee", "Cara Fox");
        for (Map<String, Object> m : out) {
            assertThat(m.keySet()).containsExactlyInAnyOrder("memberId", "name", "reason", "followUpOpen");
            assertThat((String) m.get("reason")).doesNotContainPattern("\\d+ gift").doesNotContain("$");
        }
    }

    @Test
    @DisplayName("a group the viewer may not see is not computed and not in the answer")
    void groupsFollowAccess() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        MemberEngagementSnapshotRepository snaps = mock(MemberEngagementSnapshotRepository.class);
        CareListService svc = new CareListService(jdbc, snaps);
        Map<String, Object> out = svc.list("C1", new Access(false, false, false, false), MON);
        assertThat(out).containsOnlyKeys("access");
        verifyNoInteractions(jdbc, snaps);                    // nothing is read at all

        when(snaps.latestDateOnOrBefore("C1", MON)).thenReturn(null);
        Map<String, Object> missedOnly = svc.list("C1", new Access(true, false, false, false), MON);
        assertThat(missedOnly).containsKeys("missed").doesNotContainKeys("giving", "guests", "dates");
        assertThat(svc.counts("C1", new Access(true, false, false, false), MON)).containsOnlyKeys("missed");
    }

    // ---------------------------------------------------------------- controller

    private static MockHttpServletRequest session(Integer appUserId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1");
        s.setAttribute("username", "ann"); s.setAttribute("role", "User");
        if (appUserId != null) s.setAttribute("appUserId", appUserId);
        req.setSession(s);
        return req;
    }

    private static AiAccessPolicy.AiAccess ai(boolean income, boolean followUps) {
        return new AiAccessPolicy.AiAccess("User", "ann", false, false, false, false, income, false, false, false,
                false, false, false, followUps, false, false, false, false, false, false, Set.of());
    }

    @Test
    @DisplayName("the list needs Follow-Ups; Missed also needs Attendance; Giving also needs Income")
    void controllerAccess() {
        CareListService svc = mock(CareListService.class);
        CareListSubscriptionRepository subs = mock(CareListSubscriptionRepository.class);
        AiAccessPolicy policy = mock(AiAccessPolicy.class);
        CareListController c = new CareListController(svc, subs, policy);

        when(policy.resolve(any(), eq("C1"))).thenReturn(ai(true, false));           // Income but no Follow-Ups
        assertThat(c.list(session(7)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.counts(session(7)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.setEmail(Map.of("enabled", true), session(7)).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(svc, subs);

        when(policy.resolve(any(), eq("C1"))).thenReturn(ai(false, true));           // Follow-Ups only
        when(policy.crossAccess(any(), eq("C1"))).thenReturn(new AiAccessPolicy.CrossAccess(false, false));
        when(svc.list(eq("C1"), any(), any())).thenReturn(Map.of());
        c.list(session(7));
        verify(svc).list(eq("C1"), eq(new Access(false, true, false, true)), any());

        when(policy.resolve(any(), eq("C1"))).thenReturn(ai(true, true));            // + Income + Attendance
        when(policy.crossAccess(any(), eq("C1"))).thenReturn(new AiAccessPolicy.CrossAccess(true, false));
        c.list(session(7));
        verify(svc).list(eq("C1"), eq(new Access(true, true, true, true)), any());
    }

    @Test
    @DisplayName("the Monday email is switched on and off by each login for itself only")
    @SuppressWarnings("unchecked")
    void emailSwitch() {
        CareListService svc = mock(CareListService.class);
        CareListSubscriptionRepository subs = mock(CareListSubscriptionRepository.class);
        AiAccessPolicy policy = mock(AiAccessPolicy.class);
        when(policy.resolve(any(), eq("C1"))).thenReturn(ai(false, true));
        when(policy.crossAccess(any(), eq("C1"))).thenReturn(AiAccessPolicy.CrossAccess.none());
        CareListController c = new CareListController(svc, subs, policy);

        when(subs.findByAppClientIdAndAppUserId("C1", 7)).thenReturn(Optional.empty());
        when(subs.existsByAppClientIdAndAppUserId("C1", 7)).thenReturn(true);
        ResponseEntity<?> on = c.setEmail(Map.of("enabled", true, "appUserId", 99), session(7));   // a userId in the body is ignored
        assertThat((Map<String, Object>) on.getBody()).containsEntry("enabled", true);
        org.mockito.ArgumentCaptor<CareListSubscription> saved = org.mockito.ArgumentCaptor.forClass(CareListSubscription.class);
        verify(subs).save(saved.capture());
        assertThat(saved.getValue().getAppUserId()).isEqualTo(7);
        assertThat(saved.getValue().getAppClientId()).isEqualTo("C1");

        CareListSubscription row = new CareListSubscription();
        when(subs.findByAppClientIdAndAppUserId("C1", 7)).thenReturn(Optional.of(row));
        c.setEmail(Map.of("enabled", false), session(7));
        verify(subs).delete(row);

        assertThat(c.setEmail(Map.of("enabled", true), session(null)).getStatusCode().value()).isEqualTo(400);   // not a staff login
        assertThat((Map<String, Object>) c.email(session(null)).getBody()).containsEntry("available", false);
    }

    // ---------------------------------------------------------------- Monday email

    private record Sched(CareListScheduler s, NamedParameterJdbcTemplate jdbc, CareListService svc, UserPermissionsRepository perms,
                         ReminderSentLogRepository log, EmailService email, SubscriptionService plan) {}

    private static Sched sched() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        CareListService svc = mock(CareListService.class);
        UserPermissionsRepository perms = mock(UserPermissionsRepository.class);
        ReminderSentLogRepository log = mock(ReminderSentLogRepository.class);
        EmailService email = mock(EmailService.class);
        SubscriptionService plan = mock(SubscriptionService.class);
        when(plan.isAccountActive(anyString())).thenReturn(true);
        when(plan.isFeatureEnabled(anyString(), anyString())).thenReturn(true);
        when(perms.findByAppUserId(any())).thenReturn(Optional.empty());
        when(log.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        CareListScheduler s = new CareListScheduler(jdbc, svc, perms, log, email, plan);
        s.baseUrl = "https://app.example/";
        return new Sched(s, jdbc, svc, perms, log, email, plan);
    }

    private static Map<String, Object> login(int id, String role, String privileges) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("app_client_id", "C1"); m.put("id", id); m.put("email", "ann@example.test"); m.put("role", role); m.put("privileges", privileges);
        return m;
    }

    @Test
    @DisplayName("email: numbers and a link only — no names, never the giving group; one per login per Monday; nothing on other days")
    void mondayEmail() throws Exception {
        Sched x = sched();
        when(x.jdbc.queryForList(anyString(), anyMap())).thenReturn(List.of(login(7, "Admin", null)));
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("missed", 3); counts.put("guests", 1); counts.put("dates", 0);
        when(x.svc.counts(eq("C1"), any(), eq(MON))).thenReturn(counts);

        assertThat(x.s.runFor(MON.plusDays(1))).isZero();                      // a Tuesday
        verifyNoInteractions(x.email);

        assertThat(x.s.runFor(MON)).isEqualTo(1);
        org.mockito.ArgumentCaptor<Access> access = org.mockito.ArgumentCaptor.forClass(Access.class);
        verify(x.svc).counts(eq("C1"), access.capture(), eq(MON));
        assertThat(access.getValue().giving()).isFalse();                      // never asked for, whatever the login may see
        org.mockito.ArgumentCaptor<String> html = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(x.email).sendOrgEmailOrThrow(eq("ann@example.test"), eq("Your care list for this week"), html.capture(), eq("C1"));
        assertThat(html.getValue()).contains("<strong>3</strong> regular attenders have").contains("<strong>1</strong> recent guest has")
                .contains("https://app.example/followups?tab=care").doesNotContain("birthday").doesNotContainIgnoringCase("giv").doesNotContainIgnoringCase("gift");

        when(x.log.existsByAppClientIdAndReminderTypeAndReferenceKeyAndSentDate("C1", "CARE_LIST", "user_7", MON)).thenReturn(true);
        assertThat(x.s.runFor(MON)).isZero();                                  // already sent this Monday
    }

    @Test
    @DisplayName("email: re-checked at send time — role, Follow-Ups permission, plan, account; nothing when all numbers are zero; claim released on failure")
    void mondayEmailChecks() throws Exception {
        Sched x = sched();
        assertThat(x.s.access("C1", "Accountant", 7, null).any()).isFalse();                       // cannot open Follow-Ups
        assertThat(x.s.access("C1", "Member", 7, null).any()).isFalse();
        assertThat(x.s.access("C1", "Admin", 7, "{\"more.followups\":false}").any()).isFalse();    // permission taken away
        assertThat(x.s.access("C1", "Admin", 7, "{\"more\":false}").any()).isFalse();              // whole section unticked
        Access noAttendance = x.s.access("C1", "Admin", 7, "{\"general.attendance\":false}");
        assertThat(noAttendance).isEqualTo(new Access(false, true, false, true));
        UserPermissions saved = new UserPermissions(); saved.setPermissions("{\"more.followups\":false}");
        when(x.perms.findByAppUserId(8)).thenReturn(Optional.of(saved));                           // the saved map wins over the login's own
        assertThat(x.s.access("C1", "Admin", 8, null).any()).isFalse();
        when(x.plan.isFeatureEnabled("C2", "followUps")).thenReturn(false);
        assertThat(x.s.access("C2", "Admin", 7, null).any()).isFalse();
        when(x.plan.isAccountActive("C3")).thenReturn(false);
        assertThat(x.s.access("C3", "Admin", 7, null).any()).isFalse();

        when(x.jdbc.queryForList(anyString(), anyMap())).thenReturn(List.of(login(7, "Admin", null)));
        when(x.svc.counts(eq("C1"), any(), eq(MON))).thenReturn(Map.of("missed", 0, "guests", 0, "dates", 0));
        assertThat(x.s.runFor(MON)).isZero();
        verify(x.email, never()).sendOrgEmailOrThrow(any(), any(), any(), any());

        when(x.svc.counts(eq("C1"), any(), eq(MON))).thenReturn(Map.of("guests", 2));
        org.mockito.Mockito.doThrow(new RuntimeException("smtp")).when(x.email).sendOrgEmailOrThrow(any(), any(), any(), any());
        assertThat(x.s.runFor(MON)).isZero();
        verify(x.log).delete(any());                                            // so next run can try again
    }

    // ---------------------------------------------------------------- wiring and pages

    @Test
    @DisplayName("the path is behind the Follow-Ups permission and the plan's Follow-ups feature; the subscriber query joins on the church")
    void wiring() throws Exception {
        String catalog = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/PermissionApiCatalog.java"));
        assertThat(catalog).contains("new Rule(\"/api/care-list\",         false, List.of(\"more.followups\"))");
        assertThat(PermissionApiCatalog.class).isNotNull();
        String features = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/SubscriptionFeatureCatalog.java"));
        assertThat(features).contains("\"/followups\", \"/api/followups\", \"/api/care-list\"");
        assertThat(SubscriptionFeatureCatalog.class).isNotNull();
        String sched = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/care/CareListScheduler.java"));
        assertThat(sched).contains("u.client_id = s.app_client_id").contains("u.delete_flag = false AND u.enabled = true");
        for (String sql : List.of(CareListService.LIVE_MEMBERS, CareListService.OPEN_MEMBER_FOLLOW_UPS, CareListService.UNCONTACTED_GUESTS, CareListService.DATED_MEMBERS)) {
            assertThat(sql).contains(":cid");
        }
        assertThat(CareListService.UNCONTACTED_GUESTS).contains("fu.client_id = :cid");
        assertThat(Files.readString(Paths.get("scripts/sql/migrate_production.sql"))).contains("CREATE TABLE IF NOT EXISTS care_list_subscription");
    }

    @Test
    @DisplayName("pages: a Care list tab on Follow-Ups (no new sidebar entry), a home section with numbers, and no AI call")
    void pages() throws Exception {
        String fu = Files.readString(Paths.get("src/main/resources/static/followups.html"));
        assertThat(fu).contains("id=\"fuTab_care\"").contains("id=\"fuPane_care\"").contains("/api/care-list/email").contains("t === 'care'");
        assertThat(fu).contains("key === 'giving' ? ''");                       // a follow-up from the giving group does not say why
        String home = Files.readString(Paths.get("src/main/resources/static/home.html"));
        assertThat(home).contains("data-sid=\"s-home-care\"").contains("/api/care-list/counts").contains("needs: 'care'");
        assertThat(Files.readString(Paths.get("src/main/resources/static/shell.js"))).doesNotContain("care-list").doesNotContain("Care list");
        for (String f : List.of("care/CareListService.java", "care/CareListScheduler.java", "controller/CareListController.java")) {
            String src = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/" + f));
            assertThat(src).doesNotContain("AiClient").doesNotContain("anthropic").doesNotContain("ai.intel.MemberIntelligenceService");
        }
    }
}
