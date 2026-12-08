package com.churchgeniuspro.volunteer;

import com.churchgeniuspro.controller.VolunteerSchedulingController;
import com.churchgeniuspro.hibernate.VolunteerAssignment;
import com.churchgeniuspro.repository.VolunteerBlockoutRepository;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Candidate;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.SchedulingException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 16 (2026-12-08): volunteer auto-scheduling — order, access, wiring. The queries run in Phase16VolunteerSchedulingIT. */
@DisplayName("Phase 16 — volunteer auto-scheduling")
class VolunteerSchedulingPhase16Test {

    @Test
    @DisplayName("fair order: fewest recent turns, then longest since serving (never served first), then name")
    void fairOrder() {
        List<Candidate> list = new ArrayList<>(List.of(
                new Candidate(1, "Busy", 3, LocalDate.of(2026, 12, 6)),
                new Candidate(2, "Recent", 1, LocalDate.of(2026, 12, 6)),
                new Candidate(3, "Older", 1, LocalDate.of(2026, 11, 8)),
                new Candidate(4, "Zed", 0, null),
                new Candidate(5, "amy", 0, null),
                new Candidate(6, "LongAgo", 0, LocalDate.of(2026, 1, 4))));
        list.sort(VolunteerSchedulingService.FAIR);
        assertThat(list).extracting(Candidate::name).containsExactly("amy", "Zed", "LongAgo", "Older", "Recent", "Busy");
    }

    @Test
    @DisplayName("every query names the church, reads live rows only, and the candidate rules are all present")
    void queries() {
        String c = VolunteerSchedulingService.CANDIDATES;
        assertThat(c).contains("vp.app_client_id = :cid").contains("vpr.app_client_id = :cid").contains("f.app_client_id = :cid")
                .contains("LOWER(COALESCE(vp.status, 'active')) = 'active'")
                .contains("fm.delete_flag = false").contains("COALESCE(fm.inactive, false) = false")
                .contains("a.event_date = :date")                                     // already asked that day
                .contains("b.start_date <= :date AND b.end_date >= :date");           // unavailable
        assertThat(VolunteerSchedulingService.NEEDS_REPLACEMENT).contains("a.app_client_id = :cid").contains("a.event_date >= :today")
                .contains("n.replaces_assignment_id = a.id");
        assertThat(VolunteerSchedulingService.ROLE).contains("app_client_id = :cid");
        assertThat(VolunteerSchedulingService.FILLED).contains("a.app_client_id = :cid");
    }

    // ---------------------------------------------------------------- controller

    private static MockHttpServletRequest staff(String role) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        req.setSession(s);
        return req;
    }

    private static MockHttpServletRequest member(Integer memberId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1");
        if (memberId != null) s.setAttribute("memberId", memberId);
        req.setSession(s);
        return req;
    }

    private record Fx(VolunteerSchedulingController c, VolunteerSchedulingService svc, VolunteerBlockoutRepository repo) {}
    private static Fx fx() {
        VolunteerSchedulingService svc = mock(VolunteerSchedulingService.class);
        VolunteerBlockoutRepository repo = mock(VolunteerBlockoutRepository.class);
        return new Fx(new VolunteerSchedulingController(svc, repo, mock(NamedParameterJdbcTemplate.class)), svc, repo);
    }

    @Test
    @DisplayName("scheduling and other people's dates are for Admin logins, like the rest of the Volunteers admin API")
    void adminOnly() {
        Fx x = fx();
        for (MockHttpServletRequest req : List.of(staff("User"), staff("Accountant"), staff("Limited"), member(7), new MockHttpServletRequest())) {
            assertThat(x.c.suggest(new HashMap<>(), req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.apply(new HashMap<>(), req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.needsReplacement(req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.replace(1L, null, req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.blockouts(req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.addBlockout(new HashMap<>(Map.of("memberId", 9, "from", "2027-01-01")), req).getStatusCode().value()).isEqualTo(403);
            assertThat(x.c.removeBlockout(1L, req).getStatusCode().value()).isEqualTo(403);
        }
        verifyNoInteractions(x.svc, x.repo);
        when(x.svc.needsReplacement(eq("C1"), any())).thenReturn(List.of());
        assertThat(x.c.needsReplacement(staff("Admin")).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("a member's own dates: always the member in the session, whatever the body says; refusals are plain messages")
    void memberOwnDates() {
        Fx x = fx();
        assertThat(x.c.myBlockouts(member(null)).getStatusCode().value()).isEqualTo(401);
        assertThat(x.c.addMyBlockout(new HashMap<>(Map.of("from", "2027-01-01")), staff("Admin")).getStatusCode().value()).isEqualTo(401);   // a staff login has no member id

        Map<String, Object> body = new HashMap<>(Map.of("from", "2027-01-01", "memberId", 99));     // tries to name someone else
        when(x.svc.addBlockout(any(), anyInt(), any(), any(), any(), any(), any())).thenThrow(new SchedulingException("Those dates have passed."));
        assertThat(x.c.addMyBlockout(body, member(7)).getStatusCode().value()).isEqualTo(400);
        verify(x.svc).addBlockout(eq("C1"), eq(7), eq(LocalDate.of(2027, 1, 1)), isNull(), isNull(), eq("member:7"), any());

        x.c.removeMyBlockout(5L, member(7));
        verify(x.svc).removeBlockout("C1", 5L, 7);                             // restricted to the member's own entries
        doThrow(new SchedulingException("That entry was not found.")).when(x.svc).removeBlockout("C1", 6L, 7);
        assertThat(x.c.removeMyBlockout(6L, member(7)).getStatusCode().value()).isEqualTo(404);

        assertThat(x.c.addBlockout(new HashMap<>(Map.of("memberId", 9, "from", "not-a-date")), staff("Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(x.c.addBlockout(new HashMap<>(Map.of("from", "2027-01-01")), staff("Admin")).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("request bodies are read defensively and the church is the session's")
    void bodies() {
        Fx x = fx();
        when(x.svc.suggest(any(), any(), any(), any())).thenReturn(Map.of());
        Map<String, Object> body = new HashMap<>();
        body.put("date", "2026-12-13"); body.put("clientId", "C2");
        body.put("roles", List.of(Map.of("roleId", 1, "count", "2"), "junk", Map.of("roleId", 2)));
        x.c.suggest(body, staff("Admin"));
        verify(x.svc).suggest(eq("C1"), eq(LocalDate.of(2026, 12, 13)), eq(List.of(new VolunteerSchedulingService.Need(1, 2))), any());
        when(x.svc.replace(any(), anyLong(), any(), any())).thenThrow(new SchedulingException("Only a declined assignment can be replaced."));
        assertThat(x.c.replace(4L, Map.of("memberId", "abc"), staff("Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(x.c.replace(4L, null, staff("SuperAdmin")).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("existing data is untouched: one nullable column, one new table, existing endpoints and statuses unchanged")
    void additive() throws Exception {
        assertThat(new VolunteerAssignment().getReplacesAssignmentId()).isNull();
        String entity = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/hibernate/VolunteerAssignment.java"));
        assertThat(entity).contains("@Column(name = \"replaces_assignment_id\")\n    private Long replacesAssignmentId;");
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS volunteer_blockout").contains("ALTER TABLE volunteer_assignment ADD COLUMN IF NOT EXISTS replaces_assignment_id BIGINT;");
        String old = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/VolunteerController.java"));
        assertThat(old).contains("@PostMapping(\"/my/assignments/{id}/respond\")").contains("List.of(\"confirmed\", \"declined\", \"maybe\")")
                .doesNotContain("replacesAssignmentId").doesNotContain("VolunteerSchedulingService");
        String svc = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/volunteer/VolunteerSchedulingService.java"));
        assertThat(svc).doesNotContain("EmailService").doesNotContain("SmsService").doesNotContain("WebPushService");     // nobody is messaged by scheduling itself
    }

    @Test
    @DisplayName("pages: the Assignments tab gains the three cards; the Member Portal gains its own dates; no sidebar change")
    void pages() throws Exception {
        String page = Files.readString(Paths.get("src/main/resources/static/volunteers.html"));
        assertThat(page).contains("id=\"vsReplaceCard\"").contains("id=\"vsCard\"").contains("id=\"vbPanel\"")
                .contains("/api/volunteers/schedule/suggest").contains("/api/volunteers/schedule/apply").contains("/api/volunteers/schedule/replace/")
                .contains("onclick=\"openAssignModal(null)\"");                 // the manual form is still there
        String portal = Files.readString(Paths.get("src/main/resources/static/memberHome.html"));
        assertThat(portal).contains("id=\"vbMyList\"").contains("/api/volunteers/my/blockouts").doesNotContain("/api/volunteers/blockouts'");
        assertThat(Files.readString(Paths.get("src/main/resources/static/shell.js"))).doesNotContain("schedule/suggest");
    }
}
