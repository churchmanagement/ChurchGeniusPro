package com.churchgeniuspro.home;

import com.churchgeniuspro.controller.FavoritesController;
import com.churchgeniuspro.controller.HomeSummaryController;
import com.churchgeniuspro.hibernate.FollowUp;
import com.churchgeniuspro.hibernate.PrayerRequest;
import com.churchgeniuspro.hibernate.UserFavorite;
import com.churchgeniuspro.hibernate.UserFavoriteSeed;
import com.churchgeniuspro.hibernate.WorshipAssignment;
import com.churchgeniuspro.hibernate.WorshipAssignmentMember;
import com.churchgeniuspro.hibernate.WorshipGroup;
import com.churchgeniuspro.hibernate.WorshipInstrument;
import com.churchgeniuspro.hibernate.WorshipSong;
import com.churchgeniuspro.repository.FollowUpRepository;
import com.churchgeniuspro.repository.PrayerRequestRepository;
import com.churchgeniuspro.repository.UserFavoriteRepository;
import com.churchgeniuspro.repository.UserFavoriteSeedRepository;
import com.churchgeniuspro.repository.WorshipAssignmentMemberRepository;
import com.churchgeniuspro.repository.WorshipAssignmentRepository;
import com.churchgeniuspro.repository.WorshipGroupRepository;
import com.churchgeniuspro.repository.WorshipInstrumentRepository;
import com.churchgeniuspro.repository.WorshipSongRepository;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.FavoriteDefaults;
import com.churchgeniuspro.util.PermissionApiCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Phase 12 (2026-12-07): the home page's follow-ups, prayer requests and next-service
 * sections, and starter Favorites. What matters: each section needs its page's
 * permission, everything is read inside the session's own church, a home that was
 * already arranged is left as it is, and starter Favorites are given once.
 */
@DisplayName("Phase 12 — role-based home and starter Favorites")
@SuppressWarnings("unchecked")
class HomeRolePhase12Test {

    static final String A = "CHR-A";

    // ── fixtures ────────────────────────────────────────────────────────────

    final FollowUpRepository followUps = mock(FollowUpRepository.class);
    final PrayerRequestRepository prayers = mock(PrayerRequestRepository.class);
    final WorshipAssignmentRepository assignments = mock(WorshipAssignmentRepository.class);
    final WorshipAssignmentMemberRepository assignmentMembers = mock(WorshipAssignmentMemberRepository.class);
    final WorshipInstrumentRepository instruments = mock(WorshipInstrumentRepository.class);
    final WorshipGroupRepository groups = mock(WorshipGroupRepository.class);
    final WorshipSongRepository songs = mock(WorshipSongRepository.class);
    final HomeSummaryService service = new HomeSummaryService(followUps, prayers, assignments, assignmentMembers, instruments, groups, songs);

    static Date date(LocalDate d) { return Date.from(d.atStartOfDay(ZoneId.systemDefault()).toInstant()); }

    static FollowUp followUp(long id, String title, LocalDate due, String priority) {
        FollowUp f = new FollowUp();
        f.setId(id); f.setTitle(title); f.setPriority(priority); f.setStatus("PENDING");
        f.setDescription("private notes that must not reach the home page");
        if (due != null) f.setDueDate(date(due));
        return f;
    }

    static MockHttpServletRequest session(String role, String church, String user) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", church); s.setAttribute("clientId", church);
        s.setAttribute("username", user); s.setAttribute("role", role);
        req.setSession(s);
        return req;
    }

    // ── follow-ups ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("my follow-ups: mine only, overdue flagged, no description; an administrator also gets the church's open count")
    void followUps() {
        LocalDate today = AppClock.today();
        when(followUps.aiFindByAssigneeAndStatuses(eq(A), eq("ann"), anyCollection(), any()))
                .thenReturn(List.of(followUp(1, "Call the Smiths", today.minusDays(2), "HIGH"), followUp(2, "Visit", today.plusDays(3), "LOW"),
                        followUp(3, "No date", null, null)));
        when(followUps.aiCountByAssigneeAndStatuses(eq(A), eq("ann"), anyCollection())).thenReturn(7L);
        when(followUps.aiCountByStatuses(eq(A), anyCollection())).thenReturn(31L);

        Map<String, Object> user = service.followUps(A, "ann", false);
        List<Map<String, Object>> items = (List<Map<String, Object>>) user.get("items");
        assertThat(items).extracting(m -> m.get("title")).containsExactly("Call the Smiths", "Visit", "No date");
        assertThat(items).extracting(m -> m.get("overdue")).containsExactly(true, false, false);
        assertThat(items.get(0)).doesNotContainKeys("description", "assignedTo", "createdBy");
        assertThat(user).containsEntry("mine", 7L).doesNotContainKey("churchOpen");
        verify(followUps, never()).aiCountByStatuses(anyString(), anyCollection());

        assertThat(service.followUps(A, "ann", true)).containsEntry("churchOpen", 31L);

        // the open statuses, bounded to a handful
        ArgumentCaptor<java.util.Collection<String>> st = ArgumentCaptor.forClass(java.util.Collection.class);
        ArgumentCaptor<org.springframework.data.domain.Pageable> page = ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        verify(followUps, times(2)).aiFindByAssigneeAndStatuses(eq(A), eq("ann"), st.capture(), page.capture());
        assertThat(st.getValue()).containsExactlyInAnyOrder("PENDING", "MISSED");
        assertThat(page.getValue().getPageSize()).isEqualTo(5);

        // a login with no username has no follow-ups of its own, and nothing is looked up for it
        Map<String, Object> none = service.followUps(A, " ", false);
        assertThat((List<?>) none.get("items")).isEmpty();
        assertThat(none).containsEntry("mine", 0L);
    }

    // ── prayer ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("prayer requests: title, who asked and status — never the description")
    void prayer() {
        PrayerRequest p = new PrayerRequest();
        p.setId(4L); p.setTitle("Surgery on Friday"); p.setRequesterName("Maria"); p.setStatus("New");
        p.setDescription("confidential detail");
        when(prayers.homeFindOpenNewest(eq(A), any())).thenReturn(List.of(p));
        when(prayers.aiCountOpen(A)).thenReturn(12L);
        Map<String, Object> out = service.prayer(A);
        Map<String, Object> row = ((List<Map<String, Object>>) out.get("items")).get(0);
        assertThat(row).containsEntry("title", "Surgery on Friday").containsEntry("requesterName", "Maria").containsEntry("status", "New")
                .doesNotContainKey("description");
        assertThat(out).containsEntry("open", 12L);
        assertThat(out.toString()).doesNotContain("confidential");
    }

    // ── next service ────────────────────────────────────────────────────────

    static WorshipAssignment assignment(long id, long group, LocalDate d, boolean skipped) {
        WorshipAssignment a = new WorshipAssignment();
        a.setId(id); a.setClientId(A); a.setGroupId(group); a.setAssignmentDate(d); a.setSkipped(skipped);
        return a;
    }

    @Test
    @DisplayName("next service: the earliest planned date that is not skipped, with who is serving and the songs")
    void nextService() {
        LocalDate today = AppClock.today(), sunday = today.plusDays(3), later = today.plusDays(10);
        when(assignments.findByClientIdAndAssignmentDateBetweenAndDeleteFlagFalse(A, today, today.plusDays(14)))
                .thenReturn(List.of(assignment(9, 2, later, false), assignment(7, 1, today.plusDays(1), true), assignment(8, 1, sunday, false)));
        WorshipAssignmentMember m1 = new WorshipAssignmentMember(); m1.setAssignmentId(8L); m1.setInstrumentId(5L); m1.setMemberName("Dana"); m1.setClientId(A);
        WorshipAssignmentMember m2 = new WorshipAssignmentMember(); m2.setAssignmentId(8L); m2.setInstrumentId(6L); m2.setMemberName("Lee"); m2.setClientId(A);
        WorshipAssignmentMember other = new WorshipAssignmentMember(); other.setAssignmentId(8L); other.setMemberName("Someone else's"); other.setClientId("CHR-B");
        when(assignmentMembers.findByAssignmentIdInOrderBySortOrderAsc(List.of(8L))).thenReturn(List.of(m1, m2, other));
        WorshipInstrument i5 = new WorshipInstrument(); i5.setId(5L); i5.setInstrumentName("Vocals");
        WorshipInstrument i6 = new WorshipInstrument(); i6.setId(6L); i6.setInstrumentName("Keys");
        when(instruments.findByIdIn(anyCollection())).thenReturn(List.of(i5, i6));
        WorshipGroup g = new WorshipGroup(); g.setId(1L); g.setClientId(A); g.setGroupName("Morning Team");
        when(groups.findAllById(any())).thenReturn(List.of(g));
        WorshipSong heading = new WorshipSong(); heading.setHeading(true); heading.setSongTitle("Opening");
        WorshipSong s1 = new WorshipSong(); s1.setSongTitle("Amazing Grace");
        WorshipSong s2 = new WorshipSong(); s2.setSongTitle("How Great Thou Art");
        when(songs.findByClientIdAndGroupIdAndServiceDateAndDeleteFlagFalseOrderBySortOrderAsc(A, 1L, sunday)).thenReturn(List.of(heading, s1, s2, s1));

        Map<String, Object> out = service.nextService(A);
        assertThat(out).containsEntry("date", sunday.toString()).containsEntry("daysAway", 3);
        List<Map<String, Object>> teams = (List<Map<String, Object>>) out.get("teams");
        assertThat(teams).hasSize(1);
        assertThat(teams.get(0)).containsEntry("groupName", "Morning Team");
        assertThat((List<Map<String, Object>>) teams.get(0).get("serving")).extracting(m -> m.get("name") + "/" + m.get("role"))
                .containsExactly("Dana/Vocals", "Lee/Keys");
        assertThat((List<String>) teams.get(0).get("songs")).containsExactly("Amazing Grace", "How Great Thou Art");

        when(assignments.findByClientIdAndAssignmentDateBetweenAndDeleteFlagFalse(A, today, today.plusDays(14))).thenReturn(List.of());
        Map<String, Object> nothing = service.nextService(A);
        assertThat(nothing.get("date")).isNull();
        assertThat((List<?>) nothing.get("teams")).isEmpty();
    }

    // ── who may ask ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("each section needs the permission of the page it summarises; a Member Portal login gets none of them")
    void permissions() {
        assertThat(PermissionApiCatalog.ruleFor("/api/home/followups", "GET").anyOf()).containsExactly("more.followups");
        assertThat(PermissionApiCatalog.ruleFor("/api/home/prayer", "GET").anyOf()).containsExactly("general.ministry.prayer");
        assertThat(PermissionApiCatalog.ruleFor("/api/home/next-service", "GET").anyOf()).containsExactly("general.ministry.worship");

        HomeSummaryService svc = mock(HomeSummaryService.class);
        HomeSummaryController c = new HomeSummaryController(svc);
        MockHttpServletRequest member = session("Member", A, null);
        member.getSession().setAttribute("memberId", 12);
        assertThat(c.followUps(member).getStatusCode().value()).isEqualTo(403);
        assertThat(c.prayer(member).getStatusCode().value()).isEqualTo(403);
        assertThat(c.nextService(member).getStatusCode().value()).isEqualTo(403);
        assertThat(c.prayer(new MockHttpServletRequest()).getStatusCode().value()).isIn(401, 403);
        verifyNoInteractions(svc);

        // the church comes from the session and nowhere else; only Admin / SuperAdmin see the church-wide count
        MockHttpServletRequest user = session("User", A, "ann");
        user.setParameter("clientId", "CHR-B");
        c.followUps(user);
        verify(svc).followUps(A, "ann", false);
        c.followUps(session("Admin", A, "amy"));
        verify(svc).followUps(A, "amy", true);
        for (String noChurch : new String[] { null, " " }) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.prayer(noChurch)).isInstanceOf(IllegalArgumentException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.nextService(noChurch)).isInstanceOf(IllegalArgumentException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.followUps(noChurch, "ann", true)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ── starter Favorites ───────────────────────────────────────────────────

    @Test
    @DisplayName("starter Favorites: known pages only, the server's own labels, at most six, once per login")
    void starterFavorites() {
        UserFavoriteRepository repo = mock(UserFavoriteRepository.class);
        UserFavoriteSeedRepository seeds = mock(UserFavoriteSeedRepository.class);
        FavoritesController c = new FavoritesController(repo, seeds);
        MockHttpServletRequest ann = session("User", A, "ann");

        List<Object> asked = new ArrayList<>(List.of("accounting/income", "https://evil.example/x", "accounting/income", "/prayerRequest",
                "admin/family", "general/events", "general/attendance", "more/follow-ups", "pastor/library", 42));
        ResponseEntity<?> res = c.starter(ann, Map.of("pageIds", asked));
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<String, Object>) res.getBody()).get("added")).isEqualTo(FavoriteDefaults.MAX);

        ArgumentCaptor<UserFavorite> saved = ArgumentCaptor.forClass(UserFavorite.class);
        verify(repo, times(6)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(UserFavorite::getPageId)
                .containsExactly("accounting/income", "/prayerRequest", "admin/family", "general/events", "general/attendance", "more/follow-ups");
        assertThat(saved.getAllValues()).allSatisfy(f -> {
            assertThat(f.getClientId()).isEqualTo(A);
            assertThat(f.getUserRef()).isEqualTo("user:ann");
            assertThat(f.getHref()).startsWith("/").isEqualTo(FavoriteDefaults.byId(f.getPageId()).href());
            assertThat(f.getLabel()).isEqualTo(FavoriteDefaults.byId(f.getPageId()).label());
        });
        assertThat(saved.getAllValues().get(1).getPerm()).isEqualTo("general.ministry.prayer");
        ArgumentCaptor<UserFavoriteSeed> seed = ArgumentCaptor.forClass(UserFavoriteSeed.class);
        verify(seeds).save(seed.capture());
        assertThat(seed.getValue().getUserRef()).isEqualTo("user:ann");
        assertThat(seed.getValue().getAdded()).isEqualTo(6);

        // second time: already offered → nothing is added, even though the list is empty again
        when(seeds.existsByClientIdAndUserRef(A, "user:ann")).thenReturn(true);
        assertThat(((Map<String, Object>) c.starter(ann, Map.of("pageIds", List.of("admin/family"))).getBody()).get("added")).isEqualTo(0);
        verify(repo, times(6)).save(any());
        verify(seeds, times(1)).save(any());
    }

    @Test
    @DisplayName("starter Favorites: a login that already has favorites is only marked; member and church logins are not offered any")
    void starterLeavesExistingAlone() {
        UserFavoriteRepository repo = mock(UserFavoriteRepository.class);
        UserFavoriteSeedRepository seeds = mock(UserFavoriteSeedRepository.class);
        FavoritesController c = new FavoritesController(repo, seeds);
        when(repo.countByClientIdAndUserRef(A, "user:bob")).thenReturn(2L);
        assertThat(((Map<String, Object>) c.starter(session("Admin", A, "bob"), Map.of("pageIds", List.of("admin/family"))).getBody()).get("added")).isEqualTo(0);
        verify(repo, never()).save(any());
        verify(seeds).save(any());                 // remembered, so emptying the list later does not bring a starter list

        MockHttpServletRequest member = session("Member", A, null);
        member.getSession().setAttribute("memberId", 12);
        c.starter(member, Map.of("pageIds", List.of("admin/family")));
        MockHttpServletRequest church = session("SuperAdmin", A, "owner");
        church.getSession().setAttribute("church", true);
        c.starter(church, Map.of("pageIds", List.of("admin/family")));
        c.starter(session("User", A, "cy"), null);           // no body: marked, nothing added
        verify(repo, never()).save(any());
        verify(seeds, times(2)).save(any());
        assertThat(c.starter(new MockHttpServletRequest(), Map.of()).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("the starter pages are app pages, each listed once")
    void starterCatalog() {
        assertThat(FavoriteDefaults.PAGES).extracting(FavoriteDefaults.Page::pageId).doesNotHaveDuplicates();
        assertThat(FavoriteDefaults.PAGES).allSatisfy(p -> {
            assertThat(p.href()).startsWith("/").doesNotContain("//").doesNotContain(":");
            assertThat(p.label()).isNotBlank();
            // an in-page ("route") favorite carries the permission the sidebar checks before showing it
            if (p.pageId().startsWith("/")) assertThat(p.perm()).isNotBlank();
        });
        assertThat(FavoriteDefaults.byId("https://evil.example/x")).isNull();
        assertThat(FavoriteDefaults.byId(null)).isNull();
    }

    // ── wiring ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("home page: three sections behind their calls, a saved layout wins, and the new table is in the migration")
    void wiring() throws Exception {
        String home = Files.readString(Paths.get("src/main/resources/static/home.html"));
        assertThat(home).contains("data-sid=\"s-home-followups\"", "data-sid=\"s-home-prayer\"", "data-sid=\"s-home-sunday\"",
                "needs: 'followups'", "needs: 'prayer'", "needs: 'sunday'",
                ".filter(s => !s.needs || _homeAllowed[s.needs])",
                "_orderIsDefault = !order.length;",
                "return _pastorLogin() ? setup.concat(home, rest) : setup.concat(rest, home);");
        // the sections are filled with text nodes, never markup
        String loaders = home.substring(home.indexOf("const _homeAllowed"), home.indexOf("async function loadSetupChecklist()"));
        assertThat(loaders).doesNotContain("innerHTML", "insertAdjacentHTML");

        String shell = Files.readString(Paths.get("src/main/resources/static/shell.js"));
        assertThat(shell).contains("fetch('/api/favorites/starter'", "window.CGP_navFinal = function ()",
                "if ((window.CGP_FAVORITES || []).length) return;", "localStorage.getItem('role') === 'Member'");
        // every id the browser may offer is one the server knows
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{ id: '([^']+)'").matcher(
                shell.substring(shell.indexOf("var STARTER = ["), shell.indexOf("function navVisible")));
        int n = 0;
        while (m.find()) { n++; assertThat(FavoriteDefaults.byId(m.group(1))).as(m.group(1)).isNotNull(); }
        assertThat(n).isEqualTo(FavoriteDefaults.PAGES.size());
        assertThat(Files.readString(Paths.get("src/main/resources/static/session.js"))).contains("if (window.CGP_navFinal) window.CGP_navFinal();");

        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        // this phase's own section only: from its heading to the next section's rule line (later phases add their own below)
        int from = sql.indexOf("Phase 12: starter Favorites"), ownRule = sql.indexOf("\n-- ──", from), next = sql.indexOf("\n-- ──", ownRule + 1);
        String section = sql.substring(from, next < 0 ? sql.length() : next);
        assertThat(section).contains("CREATE TABLE IF NOT EXISTS user_favorite_seed", "CONSTRAINT uq_user_favorite_seed UNIQUE (client_id, user_ref)");
        assertThat(section).doesNotContain("ALTER TABLE", "DROP ", "UPDATE ", "DELETE ");
    }
}
