package com.churchgeniuspro.integration;

import com.churchgeniuspro.controller.AccountingReportController;
import com.churchgeniuspro.hibernate.AttendanceRecord;
import com.churchgeniuspro.hibernate.Expense;
import com.churchgeniuspro.hibernate.Income;
import com.churchgeniuspro.hibernate.MainSource;
import com.churchgeniuspro.hibernate.Purpose;
import com.churchgeniuspro.hibernate.SubSource;
import com.churchgeniuspro.reportbuilder.ReportBuilderService;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Kind;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Line;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Report;
import com.churchgeniuspro.reportbuilder.ReportPeriods;
import com.churchgeniuspro.reportbuilder.ReportPeriods.Range;
import com.churchgeniuspro.repository.AttendanceRecordRepository;
import com.churchgeniuspro.repository.ExpenseRepository;
import com.churchgeniuspro.repository.IncomeRepository;
import com.churchgeniuspro.repository.MainSourceRepository;
import com.churchgeniuspro.repository.PurposeRepository;
import com.churchgeniuspro.repository.SubSourceRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 14 (2026-12-08) on a real PostgreSQL with two churches: the Report Builder queries
 * run, a calendar year equals the existing Financial Report to the cent, period ends are
 * inclusive, deleted rows are left out and each church sees only its own figures.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase14ReportBuilderIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Phase 14 — Report Builder on PostgreSQL (two churches)")
class Phase14ReportBuilderIT {

    static PostgreSQLContainer<?> POSTGRES;

    static boolean databaseAvailable() {
        if (System.getenv("CGP_IT_JDBC_URL") != null) return true;
        try { return DockerClientFactory.instance().isDockerAvailable(); } catch (Throwable t) { return false; }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        String url = System.getenv("CGP_IT_JDBC_URL");
        if (url != null) {
            r.add("spring.datasource.url", () -> url);
            r.add("spring.datasource.username", () -> System.getenv().getOrDefault("CGP_IT_JDBC_USER", "postgres"));
            r.add("spring.datasource.password", () -> System.getenv().getOrDefault("CGP_IT_JDBC_PASSWORD", ""));
            return;
        }
        POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
        POSTGRES.start();
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static final String A = "CGP-P14-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");

    @Autowired ReportBuilderService builder;
    @Autowired AccountingReportController financial;
    @Autowired MainSourceRepository mainSources;
    @Autowired SubSourceRepository subSources;
    @Autowired PurposeRepository purposes;
    @Autowired IncomeRepository incomes;
    @Autowired ExpenseRepository expenses;
    @Autowired AttendanceRecordRepository attendance;
    @Autowired JdbcTemplate jdbc;

    void income(String cid, SubSource ss, String date, String amount, boolean deleted) {
        Income i = new Income(); i.setAppClientId(cid); i.setSubSource(ss); i.setGuestName("Guest"); i.setIncomeDate(LocalDate.parse(date)); i.setAmount(new BigDecimal(amount));
        i = incomes.save(i);
        if (deleted) jdbc.update("update income set delete_flag = true where id = ?", i.getId());
    }

    void expense(String cid, MainSource ms, Purpose p, String date, String amount) {
        Expense e = new Expense(); e.setAppClientId(cid); e.setMainSource(ms); e.setPurpose(p); e.setExpenseDate(LocalDate.parse(date)); e.setAmount(new BigDecimal(amount));
        expenses.save(e);
    }

    void attend(String cid, String service, String date, String status, int times) {
        for (int n = 0; n < times; n++) {
            AttendanceRecord a = new AttendanceRecord(); a.setClientId(cid); a.setPersonType("VISITOR"); a.setPersonName("Person " + n);
            a.setAttendanceDate(LocalDate.parse(date)); a.setStatus(status); a.setServiceType(service);
            attendance.save(a);
        }
    }

    @BeforeAll
    void seed() {
        for (String cid : List.of(A, B)) {
            boolean a = cid.equals(A);
            MainSource off = new MainSource(); off.setSourceName("Offerings"); off.setAppClientId(cid); off = mainSources.save(off);
            MainSource ops = new MainSource(); ops.setSourceName("Operations"); ops.setAppClientId(cid); ops = mainSources.save(ops);
            SubSource tithes = new SubSource(); tithes.setSourceName("Tithes"); tithes.setMainSource(off); tithes.setAppClientId(cid); tithes = subSources.save(tithes);
            SubSource missions = new SubSource(); missions.setSourceName("Missions"); missions.setMainSource(off); missions.setAppClientId(cid); missions = subSources.save(missions);
            Purpose rent = new Purpose(); rent.setPurposeName("Rent"); rent.setAppClientId(cid); rent = purposes.save(rent);
            if (a) {
                income(cid, tithes, "2026-01-01", "100.00", false);          // first day of the year
                income(cid, tithes, "2026-03-31", "50.25", false);           // last day of March: must be inside Jan–Mar
                income(cid, tithes, "2026-04-01", "7.00", false);            // first day outside Jan–Mar
                income(cid, missions, "2026-12-31", "20.00", false);         // last day of the year
                income(cid, tithes, "2026-02-10", "999.00", true);           // deleted: never counted
                income(cid, tithes, "2025-02-15", "80.00", false);           // last year
                expense(cid, ops, rent, "2026-02-01", "60.00");
                expense(cid, ops, rent, "2025-02-01", "55.00");
                attend(cid, "Sunday Service", "2026-03-01", "PRESENT", 3);
                attend(cid, "Sunday Service", "2026-03-08", "LATE", 1);
                attend(cid, "Sunday Service", "2026-03-08", "ABSENT", 2);    // not a check-in
                attend(cid, "Midweek", "2026-03-04", null, 2);
                attend(cid, "Sunday Service", "2025-03-02", "PRESENT", 2);
            } else {
                income(cid, tithes, "2026-02-01", "5000.00", false);
                expense(cid, ops, rent, "2026-02-01", "4000.00");
                attend(cid, "Sunday Service", "2026-03-01", "PRESENT", 40);
            }
        }
    }

    @AfterAll
    void cleanUp() {
        jdbc.update("delete from attendance_record where client_id in (?, ?)", A, B);
        jdbc.update("delete from income where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from expense where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from purpose where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from sub_source where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from main_source where app_client_id in (?, ?)", A, B);
    }

    static Range r(String a, String b) { return new Range(LocalDate.parse(a), LocalDate.parse(b)); }
    static Line line(Report rep, String label) { return rep.lines().stream().filter(l -> l.label().equals(label)).findFirst().orElseThrow(); }

    @Test
    @DisplayName("income: period ends are inclusive, deleted rows are left out, and the other church's money never appears")
    void incomeReport() {
        Range q1 = r("2026-01-01", "2026-03-31");
        Report rep = builder.build(A, Kind.INCOME, q1, ReportPeriods.compare("last_year", q1));
        assertThat(line(rep, "Tithes").current()).isEqualByComparingTo("150.25");
        assertThat(line(rep, "Tithes").previous()).isEqualByComparingTo("80.00");
        assertThat(line(rep, "Total income").current()).isEqualByComparingTo("150.25");
        assertThat(line(rep, "Total income").percent()).isEqualByComparingTo("87.8");
        assertThat(line(builder.build(B, Kind.INCOME, q1, null), "Total income").current()).isEqualByComparingTo("5000.00");
    }

    @Test
    @DisplayName("a calendar year equals the existing Financial Report to the cent")
    void matchesFinancialReport() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", A); s.setAttribute("clientId", A); s.setAttribute("username", "ann"); s.setAttribute("role", "Admin");
        req.setSession(s);
        @SuppressWarnings("unchecked")
        Map<String, Object> fin = (Map<String, Object>) financial.financialReport(2026, req).getBody();
        Report sum = builder.build(A, Kind.SUMMARY, r("2026-01-01", "2026-12-31"), r("2025-01-01", "2025-12-31"));
        assertThat(line(sum, "Total income").current()).isEqualByComparingTo((BigDecimal) fin.get("totalIncome")).isEqualByComparingTo("177.25");
        assertThat(line(sum, "Total expenses").current()).isEqualByComparingTo((BigDecimal) fin.get("totalExpense")).isEqualByComparingTo("60.00");
        assertThat(line(sum, "Net (income less expenses)").current()).isEqualByComparingTo((BigDecimal) fin.get("netBalance"));
        assertThat(line(sum, "Net (income less expenses)").previous()).isEqualByComparingTo("25.00");
        Report exp = builder.build(A, Kind.EXPENSE, r("2026-01-01", "2026-12-31"), null);
        assertThat(exp.lines()).extracting(Line::level, Line::label).containsExactly(
                org.assertj.core.groups.Tuple.tuple("group", "Operations"), org.assertj.core.groups.Tuple.tuple("item", "Rent"), org.assertj.core.groups.Tuple.tuple("total", "Total expenses"));
    }

    @Test
    @DisplayName("income by month: every month of the period has a line, beside the same position of the comparison period")
    void monthly() {
        Range q1 = r("2026-01-01", "2026-03-31");
        Report rep = builder.build(A, Kind.INCOME_MONTHLY, q1, ReportPeriods.compare("last_year", q1));
        assertThat(rep.lines()).extracting(Line::label).containsExactly("Jan 2026  (vs Jan 2025)", "Feb 2026  (vs Feb 2025)", "Mar 2026  (vs Mar 2025)", "Total income");
        assertThat(rep.lines()).extracting(l -> l.current().setScale(2).toPlainString()).containsExactly("100.00", "0.00", "50.25", "150.25");
        assertThat(rep.lines()).extracting(l -> l.previous().setScale(2).toPlainString()).containsExactly("0.00", "80.00", "0.00", "80.00");
    }

    @Test
    @DisplayName("attendance: check-ins per service (present or late), per church")
    void attendanceReport() {
        Range march = r("2026-03-01", "2026-03-31");
        Report rep = builder.build(A, Kind.ATTENDANCE, march, ReportPeriods.compare("last_year", march));
        assertThat(rep.lines()).extracting(Line::label, l -> l.current().intValue(), l -> l.previous().intValue()).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Midweek", 2, 0),
                org.assertj.core.groups.Tuple.tuple("Sunday Service", 4, 2),
                org.assertj.core.groups.Tuple.tuple("Total check-ins", 6, 2));
        assertThat(line(builder.build(B, Kind.ATTENDANCE, march, null), "Total check-ins").current().intValue()).isEqualTo(40);
    }
}
