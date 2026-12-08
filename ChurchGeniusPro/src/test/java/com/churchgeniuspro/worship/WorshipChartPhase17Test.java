package com.churchgeniuspro.worship;

import com.churchgeniuspro.controller.WorshipChartController;
import com.churchgeniuspro.hibernate.WorshipChart;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.WorshipChartRepository;
import com.churchgeniuspro.worship.WorshipChartService.ChartException;
import com.churchgeniuspro.worship.WorshipChartService.Usage;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 17 (2026-12-08): chord charts, CCLI details, song usage. The queries run in Phase17WorshipChartIT. */
@DisplayName("Phase 17 — chord charts and CCLI")
class WorshipChartPhase17Test {

    @Test
    @DisplayName("titles match whatever the spacing, case or end punctuation")
    void titleKey() {
        assertThat(WorshipChartService.key("Amazing Grace")).isEqualTo("amazing grace");
        assertThat(WorshipChartService.key("  amazing   GRACE. ")).isEqualTo("amazing grace");
        assertThat(WorshipChartService.key("\"Amazing Grace\"")).isEqualTo("amazing grace");
        assertThat(WorshipChartService.key("10,000 Reasons (Bless the Lord)")).isEqualTo("10,000 reasons (bless the lord");
        assertThat(WorshipChartService.key("How Great Thou Art")).isNotEqualTo(WorshipChartService.key("How Great Is Our God"));
        assertThat(WorshipChartService.key(null)).isEmpty();
        assertThat(WorshipChartService.key(" ... ")).isEmpty();
    }

    private static WorshipChartService svc(WorshipChartRepository repo) {
        when(repo.save(any())).thenAnswer(i -> { WorshipChart c = i.getArgument(0); if (c.getId() == null) c.setId(1L); return c; });
        return new WorshipChartService(repo, mock(NamedParameterJdbcTemplate.class));
    }

    @Test
    @DisplayName("saving: tidy values are stored; a bad key, CCLI number or duplicate title is refused with a message")
    void save() {
        WorshipChartRepository repo = mock(WorshipChartRepository.class);
        when(repo.findByClientIdAndTitleKey(any(), any())).thenReturn(Optional.empty());
        WorshipChartService s = svc(repo);
        WorshipChart c = s.save("C1", null, "  Amazing Grace ", " #22025 ", "John Newton", "Public Domain", "bb", "A[G]mazing\r\n[C]grace  \n\n", "ann");
        assertThat(c.getClientId()).isEqualTo("C1");
        assertThat(c.getTitle()).isEqualTo("Amazing Grace");
        assertThat(c.getTitleKey()).isEqualTo("amazing grace");
        assertThat(c.getCcliNumber()).isEqualTo("22025");
        assertThat(c.getDefaultKey()).isEqualTo("Bb");
        assertThat(c.getChart()).isEqualTo("A[G]mazing\n[C]grace");
        assertThat(c.getUpdatedBy()).isEqualTo("ann");
        assertThat(s.save("C1", null, "Song", null, null, null, "F#m", null, "ann").getDefaultKey()).isEqualTo("F#m");

        assertThatThrownBy(() -> s.save("C1", null, " ", null, null, null, null, null, "ann")).isInstanceOf(ChartException.class).hasMessageContaining("title");
        assertThatThrownBy(() -> s.save("C1", null, "Song", "CCLI-ABC", null, null, null, null, "ann")).hasMessageContaining("digits");
        assertThatThrownBy(() -> s.save("C1", null, "Song", null, null, null, "H", null, "ann")).hasMessageContaining("key");
        assertThatThrownBy(() -> s.save("C1", null, "Song", null, null, null, "Gmaj7", null, "ann")).hasMessageContaining("key");
        assertThatThrownBy(() -> s.save("C1", null, "Song", null, null, null, null, "x".repeat(WorshipChartService.MAX_CHART_CHARS + 1), "ann")).hasMessageContaining("too long");
        assertThatThrownBy(() -> s.save(" ", null, "Song", null, null, null, null, null, "ann")).isInstanceOf(ChartException.class);

        WorshipChart other = new WorshipChart(); other.setId(9L);
        when(repo.findByClientIdAndTitleKey("C1", "amazing grace")).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> s.save("C1", null, "AMAZING GRACE", null, null, null, null, null, "ann")).hasMessageContaining("already");
        when(repo.findByIdAndClientId(9L, "C1")).thenReturn(Optional.of(other));
        assertThat(s.save("C1", 9L, "Amazing Grace", null, null, null, null, null, "ann").getId()).isEqualTo(9L);     // editing itself is fine
        when(repo.findByIdAndClientId(9L, "C2")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> s.save("C2", 9L, "Amazing Grace", null, null, null, null, null, "ann")).hasMessageContaining("not found");   // another church's song
    }

    @Test
    @DisplayName("usage report periods are validated")
    void usagePeriods() {
        WorshipChartService s = svc(mock(WorshipChartRepository.class));
        assertThatThrownBy(() -> s.usage("C1", null, LocalDate.of(2026, 1, 1))).hasMessageContaining("start date");
        assertThatThrownBy(() -> s.usage("C1", LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1))).hasMessageContaining("before");
        assertThatThrownBy(() -> s.usage("C1", LocalDate.of(2020, 1, 1), LocalDate.of(2026, 1, 1))).hasMessageContaining("two years");
        assertThat(WorshipChartService.USAGE).contains("ws.client_id = :cid").contains("ws.delete_flag = false").contains("ws.is_heading = false");
        assertThat(WorshipChartService.RECENT_TITLES).contains("ws.client_id = :cid").contains("ws.delete_flag = false");
    }

    @Test
    @DisplayName("Excel: reopens; a title that looks like a formula stays text; the count is a number")
    void excel() throws Exception {
        byte[] bytes = WorshipChartService.usageWorkbook("Grace Church", LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31), List.of(
                new Usage("=HYPERLINK(\"http://x\")", "22025", "John Newton", "Public Domain", List.of(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 6))),
                new Usage("New Song", null, null, null, List.of(LocalDate.of(2026, 12, 6)))));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Grace Church");
            assertThat(sh.getRow(1).getCell(0).getStringCellValue()).isEqualTo("Song usage, Jul 1, 2026 – Dec 31, 2026");
            assertThat(sh.getRow(4).getCell(1).getStringCellValue()).isEqualTo("CCLI song number");
            assertThat(sh.getRow(5).getCell(0).getCellType()).isEqualTo(CellType.STRING);
            assertThat(sh.getRow(5).getCell(0).getStringCellValue()).startsWith("=HYPERLINK");
            assertThat(sh.getRow(5).getCell(1).getCellType()).isEqualTo(CellType.STRING);        // a CCLI number is an identifier, not a quantity
            assertThat(sh.getRow(5).getCell(4).getNumericCellValue()).isEqualTo(2d);
            assertThat(sh.getRow(5).getCell(5).getStringCellValue()).isEqualTo("2026-11-01, 2026-12-06");
            assertThat(sh.getRow(6).getCell(1).getStringCellValue()).isEmpty();
        }
    }

    // ---------------------------------------------------------------- access

    private static MockHttpServletRequest session(String role, Integer memberId, String memberPrivileges, String privileges) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("role", role);
        s.setAttribute("permissionsLoadedAt", System.currentTimeMillis());
        if (memberId != null) { s.setAttribute("memberId", memberId); s.setAttribute("username", "member" + memberId); }
        else s.setAttribute("username", "ann");
        if (memberPrivileges != null) s.setAttribute("memberPrivileges", memberPrivileges);
        if (privileges != null) s.setAttribute("privileges", privileges);
        req.setSession(s);
        return req;
    }

    @Test
    @DisplayName("access is the Worship Planning rule: staff with the worship permission, or a portal member granted both worship keys")
    void access() {
        WorshipChartService service = mock(WorshipChartService.class);
        WorshipChartController c = new WorshipChartController(service, mock(ChurchRegistrationRepository.class));

        assertThat(c.library(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(401);
        assertThat(c.library(session("Accountant", null, null, null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.library(session("Limited", null, null, null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.save(new HashMap<>(Map.of("title", "x")), session("Admin", null, null, "{\"general.ministry.worship\":false}")).getStatusCode().value()).isEqualTo(403);
        assertThat(c.library(session("Member", 7, "{\"member.worship\":false}", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.library(session("Member", 7, "{\"general.ministry.worship\":false,\"member.worship\":true}", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.library(session("Member", 7, "{\"general\":false,\"member.worship\":true}", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.library(session("Member", 7, "{\"general.ministry.worship\":true,\"member.worship\":false}", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.usage(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), session("Member", 7, "{\"member.worship\":false}", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.delete(1L, session("Member", 7, "{\"member.worship\":false}", null)).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(service);
        assertThat(c.page(session("Accountant", null, null, null))).doesNotStartWith("forward:/worship-charts");

        when(service.library(any(), any())).thenReturn(Map.of());
        assertThat(c.library(session("Admin", null, null, null)).getStatusCode().value()).isEqualTo(200);
        assertThat(c.library(session("User", null, null, "{\"general.ministry.worship\":true}")).getStatusCode().value()).isEqualTo(200);
        assertThat(c.library(session("Member", 7, "{\"general.ministry.worship\":true,\"member.worship\":true}", null)).getStatusCode().value()).isEqualTo(200);
        assertThat(c.page(session("Admin", null, null, null))).isEqualTo("forward:/worship-charts.html");
    }

    @Test
    @DisplayName("wiring: under /api/worship (existing plan and portal rules), a button on Worship Planning, no sidebar entry, set lists and the Song Book untouched")
    void wiring() throws Exception {
        String ctl = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/WorshipChartController.java"));
        assertThat(ctl).contains("\"/api/worship/charts\"").contains("\"/api/worship/charts/usage.xlsx\"");
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/SubscriptionFeatureCatalog.java"))).contains("\"/worshipCharts\"").contains("\"/api/worship\"");
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/webfilter/MemberApiScopeFilter.java"))).contains("\"/api/worship\"");
        String wp = Files.readString(Paths.get("src/main/resources/static/worshipPlanning.html"));
        assertThat(wp).contains("id=\"worshipChartsBtn\" href=\"/worshipCharts\"").contains("id=\"manageWorshipBtn\" href=\"/memberWorship\"");
        assertThat(Files.readString(Paths.get("src/main/resources/static/shell.js"))).doesNotContain("worshipCharts");
        String page = Files.readString(Paths.get("src/main/resources/static/worship-charts.html"));
        assertThat(page).doesNotContain("innerHTML").contains("/chord-transpose.js").contains("/api/worship/charts/usage.xlsx?");
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        // this phase's own section only: from its heading to the next section's rule line
        int from = sql.indexOf("Phase 17: chord charts"), rule = sql.indexOf("\n-- ──", from), next = sql.indexOf("\n-- ──", rule + 1);
        String section = sql.substring(rule, next < 0 ? sql.length() : next);
        assertThat(section).contains("CREATE TABLE IF NOT EXISTS worship_chart", "CONSTRAINT uq_worship_chart_title UNIQUE (client_id, title_key)")
                .doesNotContain("ALTER TABLE", "DROP ", "UPDATE ", "DELETE ");
        for (String untouched : List.of("hibernate/WorshipSong.java", "hibernate/Song.java", "controller/WorshipPlanningController.java", "controller/SongBookController.java")) {
            assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/" + untouched))).doesNotContain("WorshipChart").doesNotContain("ccli");
        }
        String js = Files.readString(Paths.get("src/main/resources/static/chord-transpose.js"));
        assertThat(js).doesNotContain("fetch(").doesNotContain("document.").contains("window.CGP_chords");
    }
}
