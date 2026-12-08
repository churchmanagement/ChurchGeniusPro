package com.churchgeniuspro.volunteer;

import com.churchgeniuspro.controller.BackgroundCheckController;
import com.churchgeniuspro.hibernate.VolunteerBackgroundCheck;
import com.churchgeniuspro.repository.VolunteerBackgroundCheckRepository;
import com.churchgeniuspro.volunteer.BackgroundCheckService.CheckException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 18 (2026-12-08): background-check tracking — rules, access, wiring. The queries run in Phase18BackgroundCheckIT. */
@DisplayName("Phase 18 — background-check tracking")
class BackgroundCheckPhase18Test {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    @Test
    @DisplayName("a cleared check past its expiry date reads as expired; it is current up to and including the expiry date")
    void statusRules() {
        assertThat(BackgroundCheckService.shown(null, null, TODAY)).isEqualTo("NOT_STARTED");
        assertThat(BackgroundCheckService.shown("CLEARED", null, TODAY)).isEqualTo("CLEARED");
        assertThat(BackgroundCheckService.shown("CLEARED", TODAY, TODAY)).isEqualTo("CLEARED");
        assertThat(BackgroundCheckService.shown("CLEARED", TODAY.minusDays(1), TODAY)).isEqualTo("EXPIRED");
        assertThat(BackgroundCheckService.shown("NEEDS_REVIEW", TODAY.minusDays(1), TODAY)).isEqualTo("NEEDS_REVIEW");
        assertThat(BackgroundCheckService.current("CLEARED", null, TODAY)).isTrue();
        assertThat(BackgroundCheckService.current("CLEARED", TODAY, TODAY)).isTrue();
        assertThat(BackgroundCheckService.current("CLEARED", TODAY.minusDays(1), TODAY)).isFalse();
        assertThat(BackgroundCheckService.current("IN_PROGRESS", null, TODAY)).isFalse();
        assertThat(BackgroundCheckService.STATUSES).doesNotContain("EXPIRED");     // worked out, never stored
    }

    @Test
    @DisplayName("only the outcome and its dates are stored — no report, findings or identity numbers")
    void storesNoReport() {
        List<String> fields = Arrays.stream(VolunteerBackgroundCheck.class.getDeclaredFields()).map(Field::getName).toList();
        assertThat(fields).containsExactlyInAnyOrder("id", "appClientId", "familyMemberId", "status", "provider", "checkDate", "expiryDate", "note", "updatedBy", "updatedAt");
    }

    @Test
    @DisplayName("every query names the church; the schedule rule needs a cleared, unexpired check only for a role that requires one")
    void queries() {
        assertThat(BackgroundCheckService.VOLUNTEERS).contains("vp.app_client_id = :cid").contains("f.app_client_id = :cid")
                .contains("vp.delete_flag = false").contains("fm.delete_flag = false");
        assertThat(BackgroundCheckService.LIVE_MEMBER).contains("f.app_client_id = :cid");
        assertThat(BackgroundCheckService.ROLES).contains("app_client_id = :cid").contains("delete_flag = false");
        assertThat(BackgroundCheckService.SET_ROLE).contains("app_client_id = :cid");
        assertThat(VolunteerSchedulingService.CANDIDATES)
                .contains("COALESCE((SELECT r.requires_background_check FROM volunteer_role r WHERE r.id = :role AND r.app_client_id = :cid), false) = false")
                .contains("c.app_client_id = :cid AND c.family_member_id = fm.id AND c.status = 'CLEARED'")
                .contains("c.expiry_date IS NULL OR c.expiry_date >= :date");
        assertThat(BackgroundCheckReminderScheduler.ADMINS).contains("client_id = :cid").contains("enabled = true").contains("delete_flag = false")
                .contains("'Admin', 'SuperAdmin'");
    }

    // ---------------------------------------------------------------- saving

    private record Fx(BackgroundCheckService svc, VolunteerBackgroundCheckRepository repo, NamedParameterJdbcTemplate jdbc) {}
    private static Fx fx(int liveMembers) {
        VolunteerBackgroundCheckRepository repo = mock(VolunteerBackgroundCheckRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(eq(BackgroundCheckService.LIVE_MEMBER), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(liveMembers);
        when(repo.findByAppClientIdAndFamilyMemberId(anyString(), any())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        return new Fx(new BackgroundCheckService(repo, jdbc), repo, jdbc);
    }

    @Test
    @DisplayName("saving validates the status and dates, trims text, and refuses a person from another church")
    void save() {
        Fx x = fx(1);
        Map<String, Object> out = x.svc.save("C1", 7, " cleared ", "  Acme Screening ", TODAY.minusDays(3), TODAY.plusYears(2), "  ", "ann", TODAY);
        assertThat(out).containsEntry("status", "CLEARED").containsEntry("provider", "Acme Screening").containsEntry("note", null).containsEntry("expiringSoon", false);

        for (String bad : new String[] { null, "", "EXPIRED", "passed" })
            assertThatThrownBy(() -> x.svc.save("C1", 7, bad, null, null, null, null, "ann", TODAY)).isInstanceOf(CheckException.class);
        assertThatThrownBy(() -> x.svc.save("C1", 7, "CLEARED", null, null, null, null, "ann", TODAY)).hasMessageContaining("date the check was cleared");
        assertThatThrownBy(() -> x.svc.save("C1", 7, "REQUESTED", null, TODAY.plusDays(1), null, null, "ann", TODAY)).hasMessageContaining("future");
        assertThatThrownBy(() -> x.svc.save("C1", 7, "CLEARED", null, TODAY, TODAY.minusDays(1), null, "ann", TODAY)).hasMessageContaining("before");
        assertThatThrownBy(() -> x.svc.save("C1", 7, "REQUESTED", "x".repeat(201), null, null, null, "ann", TODAY)).hasMessageContaining("too long");
        assertThatThrownBy(() -> x.svc.save(" ", 7, "REQUESTED", null, null, null, null, "ann", TODAY)).isInstanceOf(CheckException.class);

        Fx other = fx(0);
        assertThatThrownBy(() -> other.svc.save("C1", 7, "REQUESTED", null, null, null, null, "ann", TODAY)).hasMessageContaining("not found");
        verify(other.repo, never()).save(any());
    }

    @Test
    @DisplayName("a role from another church cannot be marked")
    void roleRequirement() {
        Fx x = fx(1);
        when(x.jdbc.update(eq(BackgroundCheckService.SET_ROLE), any(SqlParameterSource.class))).thenReturn(0);
        assertThatThrownBy(() -> x.svc.setRoleRequirement("C1", 5L, true)).isInstanceOf(CheckException.class).hasMessageContaining("role");
    }

    // ---------------------------------------------------------------- controller

    private static MockHttpServletRequest staff(String role) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        req.setSession(s);
        return req;
    }

    private static MockHttpServletRequest member() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("memberId", 7);
        req.setSession(s);
        return req;
    }

    @Test
    @DisplayName("Admin logins only: other staff roles, portal members and signed-out visitors are refused before anything is read")
    void adminOnly() {
        BackgroundCheckService svc = mock(BackgroundCheckService.class);
        BackgroundCheckController c = new BackgroundCheckController(svc);
        for (MockHttpServletRequest req : List.of(staff("User"), staff("Accountant"), staff("Limited"), member(), new MockHttpServletRequest())) {
            assertThat(c.overview(req).getStatusCode().value()).isEqualTo(403);
            assertThat(c.save(new HashMap<>(Map.of("memberId", 7, "status", "CLEARED")), req).getStatusCode().value()).isEqualTo(403);
            assertThat(c.role(1L, new HashMap<>(Map.of("required", true)), req).getStatusCode().value()).isEqualTo(403);
        }
        verifyNoInteractions(svc);
        when(svc.overview(eq("C1"), any())).thenReturn(Map.of());
        assertThat(c.overview(staff("Admin")).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("the church and the editor come from the session; bad input is a plain 400")
    void controllerInput() {
        BackgroundCheckService svc = mock(BackgroundCheckService.class);
        BackgroundCheckController c = new BackgroundCheckController(svc);
        Map<String, Object> body = new HashMap<>(Map.of("memberId", 7, "status", "CLEARED", "checkDate", "2026-12-01", "expiryDate", "", "appClientId", "OTHER"));
        assertThat(c.save(body, staff("Admin")).getStatusCode().value()).isEqualTo(200);
        verify(svc).save(eq("C1"), eq(7), eq("CLEARED"), any(), eq(LocalDate.of(2026, 12, 1)), eq(null), any(), eq("ann"), any());
        assertThat(c.save(new HashMap<>(Map.of("status", "CLEARED")), staff("Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(c.save(new HashMap<>(Map.of("memberId", 7, "status", "CLEARED", "checkDate", "12/01/2026")), staff("Admin")).getStatusCode().value()).isEqualTo(400);
        c.role(3L, new HashMap<>(Map.of("required", "yes")), staff("Admin"));
        verify(svc).setRoleRequirement("C1", 3L, false);                    // only a real true turns it on
    }

    // ---------------------------------------------------------------- reminder, page, migration

    @Test
    @DisplayName("the reminder email lists names and expiry dates only, escaped, with a link to the tab")
    void reminderBody() {
        String html = BackgroundCheckReminderScheduler.body(List.of(Map.of("name", "Ann <b>Lee</b>", "expiryDate", "2026-12-20", "memberId", 7, "note", "SECRET-NOTE", "provider", "Acme")),
                "https://x.test/volunteers?tab=checks");
        assertThat(html).contains("Ann &lt;b&gt;Lee&lt;/b&gt;").contains("Dec 20, 2026").contains("https://x.test/volunteers?tab=checks")
                .doesNotContain("SECRET-NOTE").doesNotContain("Acme");
    }

    @Test
    @DisplayName("the Volunteers page has the tab (hidden until the server confirms access) and the sidebar is untouched")
    void page() throws Exception {
        String html = Files.readString(Paths.get("src/main/resources/static/volunteers.html"));
        assertThat(html).contains("id=\"bcTabBtn\" style=\"display:none;\"").contains("id=\"tab-checks\"").contains("id=\"bcModal\"")
                .contains("if (name === 'checks')       bcLoad();").contains("/api/volunteers/background-checks/roles/")
                .contains("does not store the report");
        for (String st : BackgroundCheckService.STATUSES) assertThat(html).contains("<option value=\"" + st + "\">");
        assertThat(Files.readString(Paths.get("src/main/resources/static/sw.js"))).containsPattern("'cgp-v(6[4-9]|[7-9]\\d|\\d{3,})'");   // v64 or later
    }

    @Test
    @DisplayName("migration: one new table and one new nullable column, nothing that changes or removes existing data")
    void migration() throws Exception {
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        int at = sql.indexOf("Phase 18: background-check tracking");
        assertThat(at).isPositive();
        int next = sql.indexOf("\n-- ──", sql.indexOf("\n-- ──", at) + 1);
        String mine = sql.substring(at, next < 0 ? sql.length() : next);
        assertThat(mine).contains("CREATE TABLE IF NOT EXISTS volunteer_background_check")
                .contains("UNIQUE (app_client_id, family_member_id)")
                .contains("ALTER TABLE volunteer_role ADD COLUMN IF NOT EXISTS requires_background_check BOOLEAN;");
        String upper = mine.toUpperCase();
        assertThat(upper).doesNotContain("DROP ").doesNotContain("DELETE ").doesNotContain("UPDATE ").doesNotContain("NOT NULL DEFAULT");
    }
}
