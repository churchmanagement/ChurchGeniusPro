package com.churchgeniuspro.reportbuilder;

import com.churchgeniuspro.controller.ReportBuilderController;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Kind;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Line;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Report;
import com.churchgeniuspro.reportbuilder.ReportPeriods.Range;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.ExpenseRepository;
import com.churchgeniuspro.repository.IncomeRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 14 (2026-12-08): Report Builder — periods, comparison, rows, Excel, access. */
@DisplayName("Phase 14 — Report Builder")
class ReportBuilderPhase14Test {

    static LocalDate d(String s) { return LocalDate.parse(s); }
    static Range r(String a, String b) { return new Range(d(a), d(b)); }

    @Test
    @DisplayName("presets: month, quarter and year boundaries")
    void presets() {
        LocalDate today = d("2026-12-08");
        assertThat(ReportPeriods.resolve("this_month", null, null, today)).isEqualTo(r("2026-12-01", "2026-12-31"));
        assertThat(ReportPeriods.resolve("last_month", null, null, today)).isEqualTo(r("2026-11-01", "2026-11-30"));
        assertThat(ReportPeriods.resolve("this_quarter", null, null, today)).isEqualTo(r("2026-10-01", "2026-12-31"));
        assertThat(ReportPeriods.resolve("last_quarter", null, null, today)).isEqualTo(r("2026-07-01", "2026-09-30"));
        assertThat(ReportPeriods.resolve("ytd", null, null, today)).isEqualTo(r("2026-01-01", "2026-12-08"));
        assertThat(ReportPeriods.resolve("last_year", null, null, today)).isEqualTo(r("2025-01-01", "2025-12-31"));
        // January: last month and last quarter fall in the year before
        LocalDate jan = d("2027-01-15");
        assertThat(ReportPeriods.resolve("last_month", null, null, jan)).isEqualTo(r("2026-12-01", "2026-12-31"));
        assertThat(ReportPeriods.resolve("last_quarter", null, null, jan)).isEqualTo(r("2026-10-01", "2026-12-31"));
        assertThat(ReportPeriods.resolve("this_quarter", null, null, jan)).isEqualTo(r("2027-01-01", "2027-03-31"));
        assertThat(ReportPeriods.resolve("custom", d("2026-03-05"), d("2026-03-20"), today)).isEqualTo(r("2026-03-05", "2026-03-20"));
    }

    @Test
    @DisplayName("bad periods are refused with a message")
    void badPeriods() {
        LocalDate today = d("2026-12-08");
        assertThatThrownBy(() -> ReportPeriods.resolve("custom", null, d("2026-01-01"), today)).hasMessageContaining("start date");
        assertThatThrownBy(() -> ReportPeriods.resolve("custom", d("2026-02-01"), d("2026-01-01"), today)).hasMessageContaining("before");
        assertThatThrownBy(() -> ReportPeriods.resolve("custom", d("2015-01-01"), d("2026-01-01"), today)).hasMessageContaining("five years");
        assertThatThrownBy(() -> ReportPeriods.resolve("custom", d("1999-01-01"), d("1999-02-01"), today)).hasMessageContaining("2000");
        assertThatThrownBy(() -> ReportPeriods.resolve("forever", null, null, today)).hasMessageContaining("Unknown");
        assertThatThrownBy(() -> ReportPeriods.compare("sideways", r("2026-01-01", "2026-01-31"))).hasMessageContaining("Unknown");
    }

    @Test
    @DisplayName("comparison: whole months step back by months; other ranges by days; last year keeps month-ends, leap years included")
    void comparisons() {
        assertThat(ReportPeriods.compare("none", r("2026-03-01", "2026-03-31"))).isNull();
        assertThat(ReportPeriods.compare("previous", r("2026-03-01", "2026-03-31"))).isEqualTo(r("2026-02-01", "2026-02-28"));
        assertThat(ReportPeriods.compare("previous", r("2026-01-01", "2026-03-31"))).isEqualTo(r("2025-10-01", "2025-12-31"));
        assertThat(ReportPeriods.compare("previous", r("2026-01-01", "2026-12-31"))).isEqualTo(r("2025-01-01", "2025-12-31"));
        assertThat(ReportPeriods.compare("previous", r("2026-03-05", "2026-03-14"))).isEqualTo(r("2026-02-23", "2026-03-04"));   // ten days before
        assertThat(ReportPeriods.compare("last_year", r("2026-01-01", "2026-12-08"))).isEqualTo(r("2025-01-01", "2025-12-08"));
        assertThat(ReportPeriods.compare("last_year", r("2025-02-01", "2025-02-28"))).isEqualTo(r("2024-02-01", "2024-02-29"));   // into a leap year
        assertThat(ReportPeriods.compare("last_year", r("2024-02-01", "2024-02-29"))).isEqualTo(r("2023-02-01", "2023-02-28"));   // out of one
        assertThat(ReportPeriods.compare("last_year", r("2024-02-10", "2024-02-20"))).isEqualTo(r("2023-02-10", "2023-02-20"));
    }

    private static Object[] row(String a, String b, String amt) { return new Object[] { a, b, new BigDecimal(amt) }; }

    private record Svc(ReportBuilderService s, IncomeRepository inc, ExpenseRepository exp, NamedParameterJdbcTemplate jdbc) {}
    private static Svc svc() {
        IncomeRepository inc = mock(IncomeRepository.class);
        ExpenseRepository exp = mock(ExpenseRepository.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        return new Svc(new ReportBuilderService(inc, exp, jdbc), inc, exp, jdbc);
    }

    @Test
    @DisplayName("income: subtotals per category, a line for a fund found in only one period, change and percent; the end date is included")
    void incomeReport() {
        Svc x = svc();
        Range cur = r("2026-01-01", "2026-03-31"), prev = r("2025-01-01", "2025-03-31");
        // the query's upper bound is exclusive → the day after the period's last day
        List<Object[]> now = new ArrayList<>(); now.add(row("Offerings", "Tithes", "1000.00")); now.add(row("Offerings", "Missions", "250.50")); now.add(row("Events", "Camp", "300.00"));
        List<Object[]> before = new ArrayList<>(); before.add(row("Offerings", "Tithes", "800.00")); before.add(row("Offerings", "Building", "100.00"));
        when(x.inc.reportFinancialIncomeInRange(Date.valueOf("2026-01-01"), Date.valueOf("2026-04-01"), "C1")).thenReturn(now);
        when(x.inc.reportFinancialIncomeInRange(Date.valueOf("2025-01-01"), Date.valueOf("2025-04-01"), "C1")).thenReturn(before);

        Report rep = x.s.build("C1", Kind.INCOME, cur, prev);
        assertThat(rep.lines()).extracting(Line::level, Line::label, l -> l.current().toPlainString(), l -> l.previous().toPlainString()).containsExactly(
                org.assertj.core.groups.Tuple.tuple("group", "Events", "300.00", "0"),
                org.assertj.core.groups.Tuple.tuple("item", "Camp", "300.00", "0"),
                org.assertj.core.groups.Tuple.tuple("group", "Offerings", "1250.50", "900.00"),
                org.assertj.core.groups.Tuple.tuple("item", "Building", "0", "100.00"),
                org.assertj.core.groups.Tuple.tuple("item", "Missions", "250.50", "0"),
                org.assertj.core.groups.Tuple.tuple("item", "Tithes", "1000.00", "800.00"),
                org.assertj.core.groups.Tuple.tuple("total", "Total income", "1550.50", "900.00"));
        Line tithes = rep.lines().get(5), camp = rep.lines().get(1), building = rep.lines().get(3);
        assertThat(tithes.change()).isEqualByComparingTo("200.00");
        assertThat(tithes.percent()).isEqualByComparingTo("25.0");
        assertThat(camp.percent()).isNull();                                   // nothing to compare with: no percent, not "infinity"
        assertThat(building.percent()).isEqualByComparingTo("-100.0");

        Report alone = x.s.build("C1", Kind.INCOME, cur, null);
        assertThat(alone.lines()).allSatisfy(l -> { assertThat(l.previous()).isNull(); assertThat(l.change()).isNull(); assertThat(l.percent()).isNull(); });
        assertThat(alone.lines().get(alone.lines().size() - 1).current()).isEqualByComparingTo("1550.50");
    }

    @Test
    @DisplayName("summary: income, expenses and net for both periods; percent uses the size of the earlier figure when it is negative")
    void summaryReport() {
        Svc x = svc();
        Range cur = r("2026-01-01", "2026-12-31"), prev = r("2025-01-01", "2025-12-31");
        List<Object[]> i26 = new ArrayList<>(); i26.add(row("Offerings", "Tithes", "5000.00"));
        List<Object[]> e26 = new ArrayList<>(); e26.add(row("Operations", "Rent", "3000.00")); e26.add(row("Operations", "Power", "500.00"));
        List<Object[]> i25 = new ArrayList<>(); i25.add(row("Offerings", "Tithes", "2000.00"));
        List<Object[]> e25 = new ArrayList<>(); e25.add(row("Operations", "Rent", "3000.00"));
        when(x.inc.reportFinancialIncomeInRange(eq(Date.valueOf("2026-01-01")), any(), eq("C1"))).thenReturn(i26);
        when(x.exp.reportFinancialExpenseWithPurposeInRange(eq(Date.valueOf("2026-01-01")), any(), eq("C1"))).thenReturn(e26);
        when(x.inc.reportFinancialIncomeInRange(eq(Date.valueOf("2025-01-01")), any(), eq("C1"))).thenReturn(i25);
        when(x.exp.reportFinancialExpenseWithPurposeInRange(eq(Date.valueOf("2025-01-01")), any(), eq("C1"))).thenReturn(e25);
        Report rep = x.s.build("C1", Kind.SUMMARY, cur, prev);
        Line net = rep.lines().get(2);
        assertThat(net.level()).isEqualTo("total");
        assertThat(net.current()).isEqualByComparingTo("1500.00");
        assertThat(net.previous()).isEqualByComparingTo("-1000.00");
        assertThat(net.change()).isEqualByComparingTo("2500.00");
        assertThat(net.percent()).isEqualByComparingTo("250.0");               // an improvement reads as positive
        verifyNoInteractions(x.jdbc);
    }

    @Test
    @DisplayName("a church id is required and an unknown report is refused")
    void guards() {
        Svc x = svc();
        assertThatThrownBy(() -> x.s.build(" ", Kind.INCOME, r("2026-01-01", "2026-01-31"), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Kind.of("payroll")).hasMessageContaining("Unknown report");
        assertThat(Kind.of("Income_Monthly")).isEqualTo(Kind.INCOME_MONTHLY);
        for (String sql : List.of(ReportBuilderService.INCOME_BY_MONTH, ReportBuilderService.ATTENDANCE_BY_SERVICE)) {
            assertThat(sql).contains(":cid").contains("delete_flag = false").doesNotContainIgnoringCase("update ").doesNotContainIgnoringCase("insert ");
        }
    }

    @Test
    @DisplayName("Excel: reopens; numbers are number cells; a name that looks like a formula stays text; headings are frozen")
    void excel() throws Exception {
        List<Line> lines = List.of(
                new Line("group", "Offerings", new BigDecimal("1250.50"), new BigDecimal("900.00")),
                new Line("item", "=HYPERLINK(\"http://x\",\"Tithes\")", new BigDecimal("1250.50"), new BigDecimal("900.00")),
                new Line("total", "Total income", new BigDecimal("1250.50"), new BigDecimal("900.00")));
        byte[] bytes = ReportBuilderExcelWriter.write("Grace Church", new Report(Kind.INCOME, r("2026-01-01", "2026-03-31"), r("2025-01-01", "2025-03-31"), lines));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Grace Church");
            assertThat(sh.getRow(1).getCell(0).getStringCellValue()).isEqualTo("Income by category and fund");
            assertThat(sh.getRow(2).getCell(0).getStringCellValue()).isEqualTo("Period: Jan 1, 2026 – Mar 31, 2026");
            assertThat(sh.getRow(3).getCell(0).getStringCellValue()).isEqualTo("Compared with: Jan 1, 2025 – Mar 31, 2025");
            assertThat(sh.getRow(5).getCell(4).getStringCellValue()).isEqualTo("Change %");
            assertThat(sh.getPaneInformation().getHorizontalSplitPosition()).isEqualTo((short) 6);
            var formula = sh.getRow(7).getCell(0);
            assertThat(formula.getCellType()).isEqualTo(CellType.STRING);
            assertThat(formula.getStringCellValue()).startsWith("=HYPERLINK");
            assertThat(sh.getRow(7).getCell(1).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sh.getRow(7).getCell(1).getNumericCellValue()).isEqualTo(1250.50);
            assertThat(sh.getRow(7).getCell(3).getNumericCellValue()).isEqualTo(350.50);
            assertThat(sh.getRow(8).getCell(0).getStringCellValue()).isEqualTo("Total income");
            assertThat(sh.getRow(8).getCell(4).getNumericCellValue()).isEqualTo(38.9);
            assertThat(wb.getFontAt(sh.getRow(8).getCell(1).getCellStyle().getFontIndex()).getBold()).isTrue();
        }
        byte[] plain = ReportBuilderExcelWriter.write("", new Report(Kind.ATTENDANCE, r("2026-01-01", "2026-01-31"), null,
                List.of(new Line("item", "Sunday", new BigDecimal("120"), null), new Line("total", "Total check-ins", new BigDecimal("120"), null))));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(plain))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(4).getCell(1).getStringCellValue()).isEqualTo("Check-ins");
            assertThat(sh.getRow(4).getCell(2)).isNull();                      // no comparison columns
            assertThat(sh.getRow(5).getCell(1).getNumericCellValue()).isEqualTo(120d);
        }
    }

    // ---------------------------------------------------------------- controller

    private static MockHttpServletRequest session(String role) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        req.setSession(s);
        return req;
    }

    @Test
    @DisplayName("access: the Accounting Reports roles only; the attendance report only with Attendance; bad input is a 400, not an error page")
    @SuppressWarnings("unchecked")
    void controller() {
        ReportBuilderService service = mock(ReportBuilderService.class);
        ChurchRegistrationRepository churches = mock(ChurchRegistrationRepository.class);
        AiAccessPolicy policy = mock(AiAccessPolicy.class);
        ReportBuilderController c = new ReportBuilderController(service, churches, policy);
        when(churches.findByClientIdAndDeleteFlagFalse("C1")).thenReturn(Optional.empty());

        assertThat(c.options(session("User")).getStatusCode().value()).isEqualTo(403);
        assertThat(c.run("income", "ytd", null, null, "none", session("Member")).getStatusCode().value()).isEqualTo(403);
        assertThat(c.xlsx("income", "ytd", null, null, "none", session("Limited")).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(service);

        when(policy.crossAccess(any(), eq("C1"))).thenReturn(new AiAccessPolicy.CrossAccess(false, false));
        List<Map<String, Object>> offered = (List<Map<String, Object>>) ((Map<String, Object>) c.options(session("Accountant")).getBody()).get("reports");
        assertThat(offered).extracting(m -> m.get("key")).containsExactly("income", "expense", "summary", "income_monthly");
        assertThat(c.run("attendance", "ytd", null, null, "none", session("Accountant")).getStatusCode().value()).isEqualTo(403);
        assertThat(c.xlsx("attendance", "ytd", null, null, "none", session("Accountant")).getStatusCode().value()).isEqualTo(403);

        when(policy.crossAccess(any(), eq("C1"))).thenReturn(new AiAccessPolicy.CrossAccess(true, false));
        offered = (List<Map<String, Object>>) ((Map<String, Object>) c.options(session("Admin")).getBody()).get("reports");
        assertThat(offered).extracting(m -> m.get("key")).contains("attendance");

        assertThat(c.run("nonsense", "ytd", null, null, "none", session("Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(c.run("income", "custom", null, null, "none", session("Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(c.run("income", "ytd", null, null, "sideways", session("Admin")).getStatusCode().value()).isEqualTo(400);

        when(service.build(eq("C1"), eq(Kind.INCOME), any(), any())).thenAnswer(i -> new Report(Kind.INCOME, i.getArgument(2), i.getArgument(3),
                List.of(new Line("total", "Total income", new BigDecimal("10.00"), new BigDecimal("5.00")))));
        Map<String, Object> body = (Map<String, Object>) c.run("income", "custom", LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31"), "previous", session("Admin")).getBody();
        assertThat((Map<String, Object>) body.get("compare")).containsEntry("from", "2026-02-01").containsEntry("to", "2026-02-28");
        assertThat(((List<Map<String, Object>>) body.get("lines")).get(0)).containsEntry("percent", new BigDecimal("100.0"));

        ResponseEntity<?> file = c.xlsx("income", "custom", LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31"), "none", session("Admin"));
        assertThat(file.getHeaders().getFirst("Content-Disposition")).isEqualTo("attachment; filename=\"income_2026-03-01_to_2026-03-31.xlsx\"");
        assertThat(file.getHeaders().getContentType().toString()).contains("spreadsheetml");
        assertThat((byte[]) file.getBody()).startsWith((byte) 'P', (byte) 'K');
    }

    @Test
    @DisplayName("wiring: the API sits under /api/reports (existing permission and plan rules); a card on Accounting Reports; no sidebar entry; existing reports untouched")
    void wiring() throws Exception {
        String ctl = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/ReportBuilderController.java"));
        assertThat(ctl).contains("\"/api/reports/builder\"").contains("\"/api/reports/builder/xlsx\"").contains("requirePagePermission(request, \"accounting.reports\")")
                .doesNotContain("@PostMapping").doesNotContain("@PutMapping").doesNotContain("@DeleteMapping");
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/PermissionApiCatalog.java"))).contains("new Rule(\"/api/reports\",           true,  List.of(REP))");
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/SubscriptionFeatureCatalog.java"))).contains("\"/report-builder\"").contains("\"/api/reports\"");
        String hub = Files.readString(Paths.get("src/main/resources/static/accountingReports.html"));
        assertThat(hub).contains("href=\"/report-builder\"").contains("href=\"/financial-report\"").contains("id=\"qbExportCard\"");
        assertThat(Files.readString(Paths.get("src/main/resources/static/shell.js"))).doesNotContain("report-builder");
        String page = Files.readString(Paths.get("src/main/resources/static/report-builder.html"));
        assertThat(page).contains("/api/reports/builder/xlsx?").contains("data-cgp-export=\"off\"").doesNotContain("innerHTML");
    }
}
