package com.churchgeniuspro.export;

import com.churchgeniuspro.controller.AccountingExportController;
import com.churchgeniuspro.controller.MemberMergeController;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.service.MemberMergeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Phase 5 without a database (2026-12-07): the QuickBooks Online file format, who may
 * call the new endpoints, duplicate matching, and the page wiring. The totals and the
 * merge itself are proved on PostgreSQL in {@code Phase5ExportMergeIT}.
 */
@DisplayName("Phase 5 — export format, access and wiring")
class Phase5ExportTest {

    private static JournalEntry entry(String no, int lines) {
        List<JournalEntry.Line> l = new ArrayList<>();
        l.add(new JournalEntry.Line("Checking", new BigDecimal(lines - 1), null, "Deposits", null));
        for (int i = 1; i < lines; i++) l.add(new JournalEntry.Line("Tithes", null, BigDecimal.ONE, "Giving", null));
        return new JournalEntry(no, LocalDate.of(2026, 12, 6), l);
    }

    @Test @DisplayName("QuickBooks Online CSV: header, US dates, two decimals, quoting, and no cell a spreadsheet would run")
    void csvFormat() {
        JournalEntry j = new JournalEntry("CGP-I-1", LocalDate.of(2026, 1, 9), List.of(
                new JournalEntry.Line("Checking", new BigDecimal("1250.5"), null, "=cmd|' /C calc'!A0", null),
                new JournalEntry.Line("Income:Tithes, General", null, new BigDecimal("1250.50"), "He said \"hi\"\nline two", "@name")));
        String csv = new String(new QuickBooksOnlineJournalWriter().write(List.of(j), "f").get(0).content(), StandardCharsets.UTF_8);
        String[] rows = csv.split("\r\n");
        assertThat(rows[0]).isEqualTo("Journal No,Journal Date,Account Name,Debits,Credits,Description,Name");
        assertThat(rows[1]).isEqualTo("CGP-I-1,01/09/2026,Checking,1250.50,,\" =cmd|' /C calc'!A0\",");
        assertThat(rows[2]).isEqualTo("CGP-I-1,01/09/2026,\"Income:Tithes, General\",,1250.50,\"He said \"\"hi\"\" line two\",\" @name\"");
        assertThat(rows).hasSize(3);
    }

    @Test @DisplayName("files stay under QuickBooks' 1,000-row limit and a journal is never split across two files")
    void splitting() {
        List<JournalEntry> entries = new ArrayList<>();
        for (int i = 0; i < 25; i++) entries.add(entry("J" + i, 100));           // 2,500 rows
        List<AccountingExportWriter.ExportFile> files = new QuickBooksOnlineJournalWriter().write(entries, "base");
        assertThat(files).hasSize(3);
        assertThat(files).extracting(AccountingExportWriter.ExportFile::fileName)
                .containsExactly("base-part1of3.csv", "base-part2of3.csv", "base-part3of3.csv");
        int total = 0;
        for (AccountingExportWriter.ExportFile f : files) {
            assertThat(f.rows()).isLessThanOrEqualTo(QuickBooksOnlineJournalWriter.MAX_ROWS_PER_FILE).isLessThan(1000);
            assertThat(f.rows() % 100).as("whole journals only").isZero();
            total += f.rows();
        }
        assertThat(total).isEqualTo(2500);
        assertThat(new QuickBooksOnlineJournalWriter().write(List.of(entry("J", 2)), "one").get(0).fileName()).isEqualTo("one.csv");
    }

    @Test @DisplayName("date range: both dates required, in order, at most a year")
    void range() {
        assertThat(AccountingExportService.range("2026-01-01", "2026-12-31")).containsExactly(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        assertThatThrownBy(() -> AccountingExportService.range("", "2026-01-01")).hasMessageContaining("start date");
        assertThatThrownBy(() -> AccountingExportService.range("2026-02-01", "2026-01-01")).hasMessageContaining("before");
        assertThatThrownBy(() -> AccountingExportService.range("2025-01-01", "2026-06-01")).hasMessageContaining("one year");
    }

    private static MockHttpServletRequest session(String role, boolean church) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.getSession(true).setAttribute("username", "u");
        req.getSession().setAttribute("clientId", church ? "CHR-1" : "USR-1");
        req.getSession().setAttribute("appClientId", "CHR-1");
        req.getSession().setAttribute("role", role);
        req.getSession().setAttribute("church", church);
        return req;
    }

    @Test @DisplayName("the export endpoints refuse anonymous, member, volunteer and church-owner sessions before touching any data")
    void exportAccess() {
        AccountingExportService svc = mock(AccountingExportService.class);
        AccountingExportController c = new AccountingExportController(svc);
        for (MockHttpServletRequest req : List.of(new MockHttpServletRequest(), session("Member", false), session("User", false), session("church", true))) {
            assertThat(c.config(null, req).getStatusCode().value()).isIn(401, 403);
            assertThat(c.preview("2026-01-01", "2026-01-31", null, null, req).getStatusCode().value()).isIn(401, 403);
            assertThat(c.download("2026-01-01", "2026-01-31", null, null, req).getStatusCode().value()).isIn(401, 403);
            assertThat(c.saveConfig(Map.of("bankAccount", "x"), req).getStatusCode().value()).isIn(401, 403);
        }
        verifyNoInteractions(svc);
    }

    @Test @DisplayName("the merge endpoints refuse anonymous, member, accountant and ordinary-user sessions; a merge needs an explicit confirmation")
    void mergeAccess() {
        MemberMergeService svc = mock(MemberMergeService.class);
        MemberMergeController c = new MemberMergeController(svc);
        for (MockHttpServletRequest req : List.of(new MockHttpServletRequest(), session("Member", false), session("User", false), session("Accountant", false))) {
            assertThat(c.duplicates(req).getStatusCode().value()).isIn(401, 403);
            assertThat(c.preview(1, 2, req).getStatusCode().value()).isIn(401, 403);
            assertThat(c.merge(Map.of("keepId", 1, "removeId", 2, "confirmed", true), req).getStatusCode().value()).isIn(401, 403);
        }
        ResponseEntity<?> r = c.merge(Map.of("keepId", 1, "removeId", 2), session("Admin", false));
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(svc);
    }

    private static FamilyMember person(String first, String last, String email, String phone, Integer mo, Integer d, Integer y) {
        FamilyMember m = new FamilyMember();
        m.setFirstName(first); m.setLastName(last); m.setEmail(email); m.setPhone(phone);
        m.setBirthdayMonth(mo); m.setBirthdayDay(d); m.setBirthdayYear(y);
        return m;
    }

    @Test @DisplayName("duplicates need the same name AND a shared email, phone or birthday — a name alone is never enough")
    void matching() throws Exception {
        var nameKey = MemberMergeService.class.getDeclaredMethod("nameKey", FamilyMember.class); nameKey.setAccessible(true);
        var evidence = MemberMergeService.class.getDeclaredMethod("evidence", FamilyMember.class, FamilyMember.class); evidence.setAccessible(true);
        FamilyMember a = person("Mary-Ann", "O'Neil", "M@x.org ", "(913) 555-0100", 3, 15, 1980);
        assertThat(nameKey.invoke(null, a)).isEqualTo(nameKey.invoke(null, person(" mary ann", "ONEIL", null, null, null, null, null)));
        assertThat(nameKey.invoke(null, person("", "Stone", null, null, null, null, null))).isNull();
        assertThat((List<?>) evidence.invoke(null, a, person("x", "y", null, null, null, null, null))).isEmpty();
        assertThat((List<?>) evidence.invoke(null, a, person("x", "y", "m@X.ORG", "+1 913.555.0100", 3, 15, null))).asList().containsExactly("email", "phone", "birthday");
        assertThat((List<?>) evidence.invoke(null, a, person("x", "y", null, "555-0100", 3, 15, 1981))).isEmpty();   // 7 digits ≠ 10; different year
        assertThat((List<?>) evidence.invoke(null, a, person("x", "y", "", "", null, null, null))).isEmpty();      // blanks never match
    }

    @Test @DisplayName("pages: Export CSV loads with the shell and makes no requests; the QuickBooks card and Find duplicates are wired")
    void wiring() throws Exception {
        String shell = Files.readString(Paths.get("src/main/resources/static/shell.js"));
        assertThat(shell).contains("add('/table-export.js', 'table-export-script')");
        String te = Files.readString(Paths.get("src/main/resources/static/table-export.js"));
        assertThat(te).doesNotContain("fetch(", "XMLHttpRequest", "innerHTML").contains("data-cgp-export", "\"'\" + v");
        String reports = Files.readString(Paths.get("src/main/resources/static/accountingReports.html"));
        assertThat(reports).contains("id=\"qbExportCard\"", "/accounting-export.js");
        assertThat(Files.readString(Paths.get("src/main/resources/static/accounting-export.js"))).doesNotContain("innerHTML").contains("/api/reports/accounting-export");
        String fam = Files.readString(Paths.get("src/main/resources/static/viewFamily.html"));
        assertThat(fam).contains("id=\"findDuplicatesBtn\"", "/member-merge.js");
        assertThat(Files.readString(Paths.get("src/main/resources/static/member-merge.js"))).doesNotContain("innerHTML").contains("confirmed: true", "window.confirm(");
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS accounting_export_map", "CREATE TABLE IF NOT EXISTS member_merge_log");
    }
}
