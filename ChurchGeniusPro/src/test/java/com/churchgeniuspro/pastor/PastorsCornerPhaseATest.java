package com.churchgeniuspro.pastor;

import com.churchgeniuspro.service.HelpAssistantAccess;
import com.churchgeniuspro.pastor.controller.PastorCornerController;
import com.churchgeniuspro.pastor.entity.PcSermon;
import com.churchgeniuspro.pastor.repository.PcSermonRepository;
import com.churchgeniuspro.pastor.service.PastorDashboardService;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.util.PermissionCatalog;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import com.churchgeniuspro.util.SubscriptionFeatureCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pastor's Corner, Phase A (2026-12-02): opt-in permission section for every role, private data per
 * login, Pro / Trial plan feature, dashboard, menu and help wiring.
 */
@DisplayName("Pastor's Corner — Phase A")
class PastorsCornerPhaseATest {

    static final String GRANTED = "{\"pastor\":true,\"pastor.sermons\":true,\"pastor.sermons.shared\":false,\"pastor.ai\":false}";

    static MockHttpServletRequest staff(String role, String privileges) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "pastor.john"); s.setAttribute("role", role); s.setAttribute("church", false);
        s.setAttribute("clientId", "CHR-1"); s.setAttribute("appClientId", "CHR-1"); s.setAttribute("appUserId", 7);
        s.setAttribute("loginId", 41L); s.setAttribute("firstName", "John"); s.setAttribute("lastName", "Doe");
        if (privileges != null) s.setAttribute("privileges", privileges);
        MockHttpServletRequest r = new MockHttpServletRequest(); r.setSession(s); return r;
    }

    static MockHttpServletRequest church() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "church1"); s.setAttribute("role", "Admin"); s.setAttribute("church", true);
        s.setAttribute("clientId", "CHR-1"); s.setAttribute("loginId", 9L);
        MockHttpServletRequest r = new MockHttpServletRequest(); r.setSession(s); return r;
    }

    static MockHttpServletRequest member(String memberRole) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "m"); s.setAttribute("role", "Member"); s.setAttribute("memberId", 5);
        s.setAttribute("memberRole", memberRole); s.setAttribute("clientId", "CHR-1");
        s.setAttribute("memberPrivileges", "{\"pastor\":true,\"pastor.sermons\":true}");
        MockHttpServletRequest r = new MockHttpServletRequest(); r.setSession(s); return r;
    }

    @Test @DisplayName("opt-in for every staff role: never-saved, defaults, missing keys, false and unreadable are all refused; explicit true opens")
    void accessRule() {
        for (String role : List.of("SuperAdmin", "Admin", "Accountant", "User", "Limited")) {
            assertThat(PastorAccess.check(staff(role, null), null).status()).as(role + " never saved").isEqualTo(403);
            assertThat(PastorAccess.check(staff(role, RolePermissionDefaults.json(role)), null).status()).as(role + " defaults").isEqualTo(403);
            assertThat(PastorAccess.check(staff(role, "{\"general\":true}"), null).status()).as(role + " missing keys").isEqualTo(403);
            assertThat(PastorAccess.check(staff(role, GRANTED), null).allowed()).as(role + " granted").isTrue();
        }
        MockHttpServletRequest granted = staff("User", GRANTED);
        assertThat(PastorAccess.allowed(granted, PastorAccess.SERMONS)).isTrue();
        assertThat(PastorAccess.allowed(granted, PastorAccess.AI)).isFalse();             // explicit false
        assertThat(PastorAccess.allowed(granted, PastorAccess.BIBLE)).isFalse();          // missing = not granted
        assertThat(PastorAccess.allowed(staff("User", "{\"pastor\":false,\"pastor.sermons\":true}"), PastorAccess.SERMONS)).isFalse();
        assertThat(PastorAccess.allowed(staff("User", "{\"pastor.sermons\":true}"), null)).isFalse();   // section never ticked
        assertThat(PastorAccess.allowed(staff("User", "not json"), null)).isFalse();
        assertThat(PastorAccess.check(staff("Visitor", GRANTED), null).status()).isEqualTo(403);       // unknown role

        Map<String, Boolean> access = PastorAccess.access(granted);
        assertThat(access).containsEntry("pastor", true).containsEntry("pastor.sermons", true)
                .containsEntry("pastor.ai", false).containsEntry("pastor.sermons.shared", false);
        assertThat(PastorAccess.access(staff("Admin", null)).values()).containsOnly(false);
    }

    @Test @DisplayName("refused sessions: none, Member Portal, Kids Portal, temporary access, NTAG, external-AI token; church login allowed")
    void sessions() {
        assertThat(PastorAccess.check(new MockHttpServletRequest(), null).status()).isEqualTo(401);
        assertThat(PastorAccess.check(member("Head"), null).status()).isEqualTo(403);      // even with the keys in its map
        assertThat(PastorAccess.check(member("Child"), null).status()).isEqualTo(403);
        MockHttpServletRequest temp = staff("User", GRANTED); temp.getSession().setAttribute("tempAccessId", 3L);
        assertThat(PastorAccess.check(temp, null).status()).isEqualTo(403);
        MockHttpServletRequest ntag = staff("User", GRANTED); ntag.getSession().setAttribute("ntagCredId", 3L);
        assertThat(PastorAccess.check(ntag, null).status()).isEqualTo(403);
        MockHttpServletRequest token = staff("Admin", GRANTED); token.getSession().setAttribute(com.churchgeniuspro.mcp.TokenSession.ATTR_TOKEN, true);
        token.getSession().setAttribute(com.churchgeniuspro.mcp.TokenSession.ATTR_SCOPES, java.util.Set.of("read"));
        assertThat(PastorAccess.check(token, null).status()).isEqualTo(403);
        assertThat(PastorAccess.check(church(), null).allowed()).isTrue();
        assertThat(PastorAccess.access(church()).values()).containsOnly(true);
        assertThat(PastorAccess.pageGuard(new MockHttpServletRequest(), null)).isEqualTo(RoleGuard.REDIRECT_LOGIN);
        assertThat(PastorAccess.pageGuard(staff("Admin", null), null)).isEqualTo(RoleGuard.FORWARD_ACCESS_DENIED);
        assertThat(PastorAccess.pageGuard(staff("Admin", GRANTED), null)).isNull();
    }

    @Test @DisplayName("defaults: no role gets any Pastor's Corner key, SuperAdmin's '*' included; the catalogue and the screen list the keys")
    void defaultsAndCatalogue() throws Exception {
        assertThat(RolePermissionDefaults.OPT_IN_SECTIONS).containsExactly("pastor");
        for (String role : RolePermissionDefaults.ROLE_DEFAULTS.keySet())
            for (String k : List.of("pastor", "pastor.sermons", "pastor.ai", "pastor.insights"))
                assertThat(RolePermissionDefaults.map(role).get(k)).as(role + " " + k).isFalse();
        assertThat(RolePermissionDefaults.map("SuperAdmin").get("admin.family")).isTrue();     // the rest of '*' unchanged
        assertThat(PermissionCatalog.keys()).contains("pastor", "pastor.sermons", "pastor.sermons.shared", "pastor.ai",
                "pastor.bible", "pastor.books", "pastor.calendar", "pastor.insights");
        assertThat(PastorAccess.SUB_KEYS).allMatch(PermissionCatalog::isKnown);

        String vu = Files.readString(Path.of("src/main/resources/static/viewUsers.html"));
        assertThat(vu).contains("key: 'pastor', label: \"Pastor's Corner\", optIn: true, staffOnly: true",
                "const OPT_IN_SECTIONS = ['pastor'];",
                "fillOptInKeys(_permMap);",
                "map[sec.key] = sec.optIn ? getLeafKeys(sec).some(k => map[k] === true)",
                "if (sec.staffOnly && _permIsMember) return;",
                "'pastor':                 'pastorsCorner',");
        String help = Files.readString(Path.of("src/main/resources/static/viewusers-help.js"));
        for (String k : PastorAccess.SUB_KEYS) assertThat(help).as("DESC " + k).contains("'" + k + "':");
    }

    @Test @DisplayName("plan feature: Pro / Trial by default, gates the page and every /api/pastor path")
    void planFeature() {
        assertThat(SubscriptionFeatureCatalog.keyForPath("/pastorsCorner")).isEqualTo("pastorsCorner");
        assertThat(SubscriptionFeatureCatalog.keyForPath("/pastorsCorner.html")).isEqualTo("pastorsCorner");
        assertThat(SubscriptionFeatureCatalog.keyForPath("/api/pastor/dashboard")).isEqualTo("pastorsCorner");
        assertThat(SubscriptionFeatureCatalog.keyForPath("/api/pastorx")).isNull();
        assertThat(SubscriptionFeatureCatalog.AI_PRO_ONLY_FEATURES).contains(PastorAccess.FEATURE);
        assertThat(SubscriptionFeatureCatalog.AI_DEFAULT_ON_PLANS).containsExactlyInAnyOrder("PRO", "TRIAL");
    }

    @Test @DisplayName("dashboard reads only the login's own sermons; others' shared / private sermons are counted, never read")
    void dashboardIsPerLogin() {
        PcSermonRepository repo = mock(PcSermonRepository.class);
        PcSermon s = new PcSermon();
        s.setId(3L); s.setTitle("Faith in hard times"); s.setMainRef("Hebrews 11:1 (KJV)"); s.setStatus("DRAFT");
        s.setPreachDate(LocalDate.of(2026, 12, 6)); s.setUpdatedAt(LocalDateTime.of(2026, 12, 1, 9, 0));
        when(repo.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNull("CHR-1", 41L)).thenReturn(4L);
        when(repo.countByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullAndStatusIn(eq("CHR-1"), eq(41L), anyCollection())).thenReturn(2L);
        when(repo.upcoming(eq("CHR-1"), eq(41L), any(), any(Pageable.class))).thenReturn(List.of(s));
        when(repo.recentlyEdited(eq("CHR-1"), eq(41L), any(Pageable.class))).thenReturn(List.of(s));
        when(repo.deadlines(eq("CHR-1"), eq(41L), any(), any(Pageable.class))).thenReturn(List.of());
        when(repo.countSharedByOthers("CHR-1", 41L)).thenReturn(5L);
        when(repo.countPrivateOfOthers("CHR-1", 41L)).thenReturn(6L);
        PastorDashboardService svc = new PastorDashboardService(repo);

        Map<String, Object> pastor = svc.dashboard("CHR-1", 41L, false, false);
        @SuppressWarnings("unchecked") Map<String, Object> counts = (Map<String, Object>) pastor.get("counts");
        assertThat(counts).containsEntry("total", 4L).containsEntry("draft", 2L).doesNotContainKeys("sharedByOthers", "privateOfOthers");
        @SuppressWarnings("unchecked") List<Map<String, Object>> up = (List<Map<String, Object>>) pastor.get("upcoming");
        assertThat(up).hasSize(1);
        assertThat(up.get(0)).containsEntry("title", "Faith in hard times").containsEntry("preachDate", "2026-12-06")
                .doesNotContainKeys("bodyHtml", "bodyText", "ownerLoginId", "appClientId");
        verify(repo, never()).countSharedByOthers(anyString(), anyLong());

        Map<String, Object> churchView = svc.dashboard("CHR-1", 41L, true, true);
        @SuppressWarnings("unchecked") Map<String, Object> c2 = (Map<String, Object>) churchView.get("counts");
        assertThat(c2).containsEntry("sharedByOthers", 5L).containsEntry("privateOfOthers", 6L);
    }

    @Test @DisplayName("every repository query filters by church AND owner (no bare findById), shared/private counts exclude the caller")
    void repositoryScoping() throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/churchgeniuspro/pastor/repository/PcSermonRepository.java"));
        for (String q : src.split("@Query\\(")) {
            if (!q.contains("from PcSermon")) continue;
            assertThat(q).contains("s.appClientId = :cid");
            assertThat(q).containsAnyOf("s.ownerLoginId = :owner", "s.ownerLoginId <> :owner");
        }
        assertThat(src).contains("s.ownerLoginId <> :owner \"\n         + \"and s.deletedAt is null and s.visibility = 'STAFF'");
        // The app only loads entities from the packages listed in @EntityScan — without this the app does not start
        assertThat(Files.readString(Path.of("src/main/java/com/churchgeniuspro/ChurchGeniusProApplication.java")))
                .contains("\"com.churchgeniuspro.pastor.entity\"");
        try (var files = Files.walk(Path.of("src/main/java/com/churchgeniuspro/pastor"))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList())
                assertThat(Files.readString(p)).as(p.toString()).doesNotContain(".findById(").doesNotContain(".findAll(");
        }
    }

    @Test @DisplayName("dashboard API: 401 / 403 / sign-in-again, then the login's own figures with its access map and the Bible notice")
    void dashboardApi() {
        PastorDashboardService svc = mock(PastorDashboardService.class);
        when(svc.dashboard(anyString(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(Map.of("counts", Map.of("total", 0L)));
        PastorCornerController c = new PastorCornerController(svc);

        assertThat(c.dashboard(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(401);
        ResponseEntity<Map<String, Object>> denied = c.dashboard(staff("SuperAdmin", null));
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getBody()).containsEntry("code", "PASTORS_CORNER_DENIED");
        assertThat(c.dashboard(member("Head")).getStatusCode().value()).isEqualTo(403);

        MockHttpServletRequest noLogin = staff("User", GRANTED); noLogin.getSession().removeAttribute("loginId");
        assertThat(c.dashboard(noLogin).getStatusCode().value()).isEqualTo(401);

        ResponseEntity<Map<String, Object>> ok = c.dashboard(staff("User", GRANTED));
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        assertThat(ok.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(ok.getBody()).containsKeys("access", "counts").containsEntry("church", false)
                .containsEntry("name", "John Doe").containsEntry("bibleNotice", PastorCornerController.BIBLE_NOTICE);
        verify(svc).dashboard("CHR-1", 41L, false, false);                 // own church, own login; no shared count without the key

        c.dashboard(church());
        verify(svc).dashboard("CHR-1", 9L, true, true);
        assertThat(PastorCornerController.BIBLE_NOTICE).contains("KJV", "WEB", "ASV", "public domain");

        assertThat(c.page(staff("Admin", GRANTED))).isEqualTo("forward:/pastorsCorner.html");
        assertThat(c.page(staff("Admin", null))).isEqualTo(RoleGuard.FORWARD_ACCESS_DENIED);
        assertThat(c.page(new MockHttpServletRequest())).isEqualTo(RoleGuard.REDIRECT_LOGIN);
    }

    @Test @DisplayName("side menu: navAccess shows the page only to granted logins; session.js / shell.js / help wiring")
    void menuAndHelp() throws Exception {
        AiAccessPolicy policy = new AiAccessPolicy();
        assertThat(policy.navAccess(staff("SuperAdmin", null), "CHR-1").get("/pastorsCorner")).isFalse();
        assertThat(policy.navAccess(staff("Admin", RolePermissionDefaults.json("Admin")), "CHR-1").get("/pastorsCorner")).isFalse();
        assertThat(policy.navAccess(staff("User", GRANTED), "CHR-1").get("/pastorsCorner")).isTrue();
        // the rest of the menu is unchanged by the grant
        assertThat(policy.navAccess(staff("Accountant", null), "CHR-1").get("/attendance")).isFalse();

        String shell = Files.readString(Path.of("src/main/resources/static/shell.js"));
        assertThat(shell).contains("{ id: 'pastor/dashboard', label: 'Dashboard', icon: '&#x1F4D6;', href: '/pastorsCorner' }");
        String session = Files.readString(Path.of("src/main/resources/static/session.js"));
        assertThat(session).contains("p.pastor === true && PASTOR_NAV[path].some(function (k) { return p[k] === true; })", "applyPastorNav();",
                "'/pastorsCorner': 'pastorsCorner'", "var isPastor   = onclick.indexOf('/pastorsCorner') !== -1;");
        assertThat(session).doesNotContain("'Member':     ['general', 'more', 'reminders', 'members', 'help', 'pastor']");

        // Help: a staff login without the key is not offered the article as accessible; with it, it is; church always
        var hs = HelpAssistantAccess.helpService();
        var article = new com.churchgeniuspro.service.HelpContentCatalog().byId("pastors_corner");
        assertThat(article).isNotNull();
        assertThat(HelpAssistantAccess.allowed(hs, article, null, "Admin", false)).isFalse();
        assertThat(HelpAssistantAccess.allowed(hs, article, "{\"general\":true}", "Admin", false)).isFalse();
        assertThat(HelpAssistantAccess.allowed(hs, article, GRANTED, "Admin", false)).isTrue();
        assertThat(HelpAssistantAccess.allowed(hs, article, null, null, true)).isTrue();
        // an older non-opt-in article keeps "missing = allowed"
        var workflows = new com.churchgeniuspro.service.HelpContentCatalog().byId("workflows");
        assertThat(HelpAssistantAccess.allowed(hs, workflows, "{\"general\":true}", "Admin", false)).isTrue();

        String page = Files.readString(Path.of("src/main/resources/static/pastorsCorner.html"));
        assertThat(page).contains("Prepare. Study. Preach. Preserve.", "Your Ministry. Your Sermons. Your AI Assistant. Powered by Church Genius Pro.",
                "/api/pastor/dashboard", "activePage: 'pastor/dashboard'", "World English Bible (WEB)");
        assertThat(page).doesNotContain("innerHTML = d.");      // server text is escaped
    }
}
