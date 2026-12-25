package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportBuilder.Block;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Report;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Viewer;
import com.churchgeniuspro.emailreport.EmailReportService.Outcome;
import com.churchgeniuspro.emailreport.EmailReportSettingsService.Days;
import com.churchgeniuspro.emailreport.EmailReportSettingsService.Refusal;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportClient;
import com.churchgeniuspro.hibernate.EmailReportSetting;
import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportClientRepository;
import com.churchgeniuspro.repository.EmailReportRunRepository;
import com.churchgeniuspro.repository.EmailReportSettingRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.MeetingRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.PlatformSettingService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.VerificationStore;
import com.churchgeniuspro.util.PublicSendLimiter;
import com.churchgeniuspro.util.SubscriptionFeatureCatalog;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-25 — scheduled email reports, phases 3 to 6: weekly, monthly and yearly reports,
 * delivery days, one report a morning, the week ahead, the never-used tip, the per-day limit
 * with its override, the plan switch and the optional forecast.
 */
@DisplayName("Email reports, phases 3 to 6")
class EmailReportPhases3to6Test {

    static final String A = "CHR-A";
    static ReportSchema schema;
    static JdbcTemplate jdbc;
    static EmailReportBuilder builder;
    static final Viewer ADMIN = new Viewer(A, 7, "pat", "Admin", 70L);

    @BeforeAll
    static void data() {
        schema = new ReportSchema();
        jdbc = new JdbcTemplate(schema.ds);
        MeetingRepository meetings = mock(MeetingRepository.class);
        when(meetings.findByAppClientIdAndDeleteFlagFalse(anyString())).thenReturn(List.of());
        builder = new EmailReportBuilder(new NamedParameterJdbcTemplate(schema.ds), meetings);
        String old = "TIMESTAMP '2026-01-05 10:00:00'";
        jdbc.update("INSERT INTO main_source (id, app_client_id, source_name, delete_flag, created_date) VALUES (1, 'CHR-A', 'General', false, " + old + ")");
        jdbc.update("INSERT INTO sub_source (id, app_client_id, source_name, main_source_id, delete_flag, created_date) VALUES (1, 'CHR-A', 'Tithe', 1, false, " + old + ")");
        jdbc.update("INSERT INTO family (id, app_client_id, delete_flag, inactive, created_date) VALUES (1, 'CHR-A', false, false, " + old + ")");
        jdbc.update("INSERT INTO family_member (id, family_id, app_client_id, delete_flag, first_name, last_name, created_date) VALUES (1, 1, 'CHR-A', false, 'A', 'B', " + old + "), (2, 1, 'CHR-A', false, 'C', 'D', " + old + ")");
        // Income: 100 on 9 Dec, 200 on 5 Dec (same week), 300 on 20 Nov, 400 on 10 Mar 2026, 999 on 2 Jan 2027.
        jdbc.update("INSERT INTO income (id, app_client_id, member_id, sub_source_id, income_date, amount, delete_flag, quick_add, created_date) VALUES "
                + "(1, 'CHR-A', 1, 1, DATE '2026-12-09', 100, false, false, " + old + "), (2, 'CHR-A', 1, 1, DATE '2026-12-05', 200, false, false, " + old + "), "
                + "(3, 'CHR-A', 2, 1, DATE '2026-11-20', 300, false, false, " + old + "), (4, 'CHR-A', 2, 1, DATE '2026-03-10', 400, false, false, " + old + "), "
                + "(5, 'CHR-A', 2, 1, DATE '2027-01-02', 999, false, false, " + old + ")");
        jdbc.update("INSERT INTO attendance_record (id, client_id, attendance_date, delete_flag, person_type, status, service_type) VALUES "
                + "(1, 'CHR-A', DATE '2026-11-22', false, 'MEMBER', 'PRESENT', 'Sunday Worship')");
        // The week ahead of Thursday 10 December: an event on the 12th, a team on the 13th, one follow-up due on the 14th; one event beyond the week.
        jdbc.update("INSERT INTO church_event (id, app_client_id, event_name, event_date, delete_flag, accommodation_available, allow_maybe_rsvp, food_available, image_present, show_registrants, created_date) VALUES "
                + "(1, 'CHR-A', 'Christmas Concert', DATE '2026-12-12', false, false, false, false, false, false, " + old + "), "
                + "(2, 'CHR-A', 'New Year Service', DATE '2027-01-01', false, false, false, false, false, false, " + old + ")");
        jdbc.update("INSERT INTO worship_group (id, client_id, group_name, delete_flag) VALUES (1, 'CHR-A', 'Team One', false)");
        jdbc.update("INSERT INTO worship_assignment (id, client_id, group_id, assignment_date, assignment_type, skipped, delete_flag) VALUES (1, 'CHR-A', 1, DATE '2026-12-13', 'auto', false, false)");
        jdbc.update("INSERT INTO worship_assignment_member (id, client_id, assignment_id, instrument_id, member_name, sort_order) VALUES (1, 'CHR-A', 1, 1, 'Ann Lee', 1)");
        jdbc.update("INSERT INTO follow_up (id, client_id, title, status, assigned_to, delete_flag, created_at, updated_at, due_date) VALUES "
                + "(1, 'CHR-A', 'Call', 'PENDING', 'sam', false, " + old + ", " + old + ", TIMESTAMP '2026-12-14 00:00:00')");
    }

    @AfterAll static void close() { schema.close(); }

    static String text(Report r, ReportSection s) {
        for (Block b : r.blocks()) if (b.section() == s) return String.join(" | ", b.lines());
        return null;
    }

    // ── content over longer periods ─────────────────────────────────────────

    @Test @DisplayName("weekly, monthly and yearly figures cover exactly their own days")
    void longerPeriods() {
        LocalDate thu = LocalDate.of(2026, 12, 10), newYear = LocalDate.of(2027, 1, 1);
        Set<ReportSection> all = Set.of(ReportSection.values());
        assertThat(text(builder.build(ADMIN, all, ReportFrequency.WEEKLY.periodFor(thu), thu, new HashMap<>()), ReportSection.INCOME))
                .isEqualTo("Income: $300.00 in 2 entries.");
        Report nov = builder.build(ADMIN, all, ReportFrequency.MONTHLY.periodFor(LocalDate.of(2026, 12, 1)), LocalDate.of(2026, 12, 1), new HashMap<>());
        assertThat(text(nov, ReportSection.INCOME)).isEqualTo("Income: $300.00 in 1 entry.");
        assertThat(text(nov, ReportSection.MINISTRY_REPORT)).isEqualTo("The Ministry Report for November 2026 is ready. Open More \u2192 Ministry Report to read or print it.");
        Report year = builder.build(ADMIN, all, ReportFrequency.YEARLY.periodFor(newYear), newYear, new HashMap<>());
        assertThat(text(year, ReportSection.INCOME)).as("2026 only: the 2 January 2027 gift is not in it").isEqualTo("Income: $1,000.00 in 4 entries.");
        assertThat(text(year, ReportSection.GIVERS)).isEqualTo("2 members gave.");
        assertThat(text(builder.build(ADMIN, all, ReportFrequency.WEEKLY.periodFor(thu), thu, new HashMap<>()), ReportSection.MINISTRY_REPORT))
                .as("the Ministry Report pointer is for monthly and yearly reports").isNull();
    }

    @Test @DisplayName("the week ahead: only the next seven days, only the login's sections, follow-ups by role")
    void weekAhead() {
        LocalDate thu = LocalDate.of(2026, 12, 10);
        List<String> ahead = builder.ahead(ADMIN, Set.of(ReportSection.values()), thu, new HashMap<>());
        assertThat(ahead).containsExactly("Coming up: Christmas Concert (Sat, Dec 12).", "Sun, Dec 13, Team One will serve: Ann Lee.", "1 follow-up is due.");
        assertThat(builder.ahead(ADMIN, List.of(ReportSection.INCOME, ReportSection.EVENTS), thu, new HashMap<>())).containsExactly("Coming up: Christmas Concert (Sat, Dec 12).");
        assertThat(builder.ahead(new Viewer(A, 8, "pat", "User", null), List.of(ReportSection.FOLLOW_UPS), thu, new HashMap<>())).as("sam's task is not pat's").isEmpty();
        assertThat(builder.ahead(new Viewer("CHR-B", 9, "x", "Admin", null), Set.of(ReportSection.values()), thu, new HashMap<>())).isEmpty();
    }

    @Test @DisplayName("the tip names only sections the login may open and the church has never used")
    void neverUsed() {
        List<ReportSection> mine = List.of(ReportSection.INCOME, ReportSection.EVENTS, ReportSection.GROUPS, ReportSection.KIDS, ReportSection.FAMILIES);
        assertThat(builder.neverUsed(ADMIN, mine, new HashMap<>())).containsExactly(ReportSection.GROUPS, ReportSection.KIDS);
        assertThat(builder.neverUsed(ADMIN, List.of(ReportSection.INCOME), new HashMap<>())).isEmpty();
        assertThat(builder.neverUsed(new Viewer("CHR-B", 9, "x", "Admin", null), List.of(ReportSection.INCOME, ReportSection.PAYROLL), new HashMap<>()))
                .containsExactly(ReportSection.INCOME, ReportSection.PAYROLL);
    }

    // ── days ────────────────────────────────────────────────────────────────

    @Test @DisplayName("which reports are due on a morning, largest first")
    void dueReports() {
        Days std = Days.STANDARD;
        assertThat(std.due(LocalDate.of(2027, 1, 1))).containsExactly(ReportFrequency.YEARLY, ReportFrequency.MONTHLY, ReportFrequency.DAILY);       // a Friday
        assertThat(std.due(LocalDate.of(2026, 11, 1))).containsExactly(ReportFrequency.MONTHLY, ReportFrequency.WEEKLY, ReportFrequency.DAILY);    // Sunday the 1st
        assertThat(std.due(LocalDate.of(2026, 12, 6))).containsExactly(ReportFrequency.WEEKLY, ReportFrequency.DAILY);
        assertThat(std.due(LocalDate.of(2026, 12, 10))).containsExactly(ReportFrequency.DAILY);
        assertThat(new Days(4, 10, 1, 2).due(LocalDate.of(2026, 12, 10))).containsExactly(ReportFrequency.MONTHLY, ReportFrequency.WEEKLY, ReportFrequency.DAILY);
        assertThat(std.weeklyText()).isEqualTo("Sunday morning");
        assertThat(std.yearlyText()).isEqualTo("January 1");
    }

    final EmailReportSettingRepository rows = mock(EmailReportSettingRepository.class);
    final EmailReportClientRepository clientRows = mock(EmailReportClientRepository.class);
    final AppUserRepository users = mock(AppUserRepository.class);
    final ServiceClientRepository serviceClients = mock(ServiceClientRepository.class);
    final PlatformSettingService platform = mock(PlatformSettingService.class);
    final SubscriptionService subscriptions = mock(SubscriptionService.class);
    final Map<String, EmailReportSetting> saved = new HashMap<>();
    final Map<String, EmailReportClient> savedClients = new HashMap<>();
    EmailReportSettingsService settings;

    @BeforeEach
    void wire() {
        settings = new EmailReportSettingsService(rows, clientRows, users, serviceClients, platform, mock(VerificationStore.class),
                mock(PublicSendLimiter.class), mock(EmailService.class));
        when(platform.get(anyString())).thenReturn(Optional.empty());
        when(rows.findByAppClientIdAndAppUserId(anyString(), any())).thenAnswer(i -> Optional.ofNullable(saved.get(i.getArgument(0) + "/" + i.getArgument(1))));
        when(rows.save(any())).thenAnswer(i -> { EmailReportSetting r = i.getArgument(0); saved.put(r.getAppClientId() + "/" + r.getAppUserId(), r); return r; });
        when(clientRows.findByAppClientId(anyString())).thenAnswer(i -> Optional.ofNullable(savedClients.get((String) i.getArgument(0))));
        when(clientRows.findAll()).thenAnswer(i -> new ArrayList<>(savedClients.values()));
        when(clientRows.save(any())).thenAnswer(i -> { EmailReportClient r = i.getArgument(0); savedClients.put(r.getAppClientId(), r); return r; });
        when(subscriptions.isFeatureEnabled(anyString(), anyString())).thenReturn(true);
    }

    @Test @DisplayName("a login's own day wins over the church's; blank goes back to the church's; bad days are refused")
    void deliveryDayChoice() {
        EmailReportClient church = new EmailReportClient(); church.setAppClientId(A); church.setWeeklyDay(1); church.setMonthlyDay(3); church.setYearlyMonth(1); church.setYearlyDay(2);
        savedClients.put(A, church);
        assertThat(settings.daysFor(A, 7)).isEqualTo(new Days(1, 3, 1, 2));
        assertThat(settings.daysFor("CHR-NEW", 7)).isEqualTo(Days.STANDARD);
        Map<String, Object> body = new HashMap<>(); body.put("weeklyDay", 5); body.put("monthlyDay", "12");
        settings.saveFlags(A, 7, body);
        assertThat(settings.daysFor(A, 7)).isEqualTo(new Days(5, 12, 1, 2));
        assertThat(settings.daysFor(A, 8)).as("another login is untouched").isEqualTo(new Days(1, 3, 1, 2));
        assertThat(saved.get(A + "/7").isAdminDaily()).as("the switches are not touched by a day change").isTrue();
        Map<String, Object> back = new HashMap<>(); back.put("weeklyDay", null);
        settings.saveFlags(A, 7, back);
        assertThat(settings.daysFor(A, 7).weekly()).isEqualTo(1);
        for (Object bad : new Object[] { 0, 8, "Friday", 2.5 }) {
            Map<String, Object> b = new HashMap<>(); b.put("weeklyDay", bad);
            assertThatThrownBy(() -> settings.saveFlags(A, 7, b)).isInstanceOf(Refusal.class);
        }
        Map<String, Object> b29 = new HashMap<>(); b29.put("monthlyDay", 29);
        assertThatThrownBy(() -> settings.saveFlags(A, 7, b29)).isInstanceOf(Refusal.class);
    }

    // ── limit, override, plan ───────────────────────────────────────────────

    static AppUser staff(int id) {
        AppUser u = new AppUser(); u.setId(id); u.setClientId(A); u.setUserId("USR-" + id); u.setRole("Admin"); u.setEnabled(true); u.setEmail("u" + id + "@x.test");
        return u;
    }

    EmailReportScheduler scheduler(EmailReportSettingsService s, EmailReportService reports, SubscriptionService subs) {
        return new EmailReportScheduler(s, reports, subs, users, mock(ReminderSentLogRepository.class), mock(EmailReportRunRepository.class), clientRows, 100);
    }

    @Test @DisplayName("day assignment: standard days while there is room, the next day when the limit would be passed; never moved; exempt churches skipped")
    void dayAssignment() {
        when(platform.get(EmailReportSettingsService.LIMIT_KEY)).thenReturn(Optional.of("3"));
        EmailReportScheduler job = scheduler(settings, mock(EmailReportService.class), subscriptions);
        job.assignDays("CHR-1", List.of(staff(1), staff(2)));
        assertThat(settings.churchDays("CHR-1")).isEqualTo(Days.STANDARD);
        when(users.countByClientIdAndDeleteFlagFalse("CHR-1")).thenReturn(2L);
        job.assignDays("CHR-2", List.of(staff(3), staff(4)));
        assertThat(settings.churchDays("CHR-2")).as("2 + 2 is over 3: Monday, the 2nd, 2 January").isEqualTo(new Days(1, 2, 1, 2));
        when(users.countByClientIdAndDeleteFlagFalse("CHR-2")).thenReturn(2L);
        job.assignDays("CHR-3", List.of(staff(5)));
        assertThat(settings.churchDays("CHR-3")).as("1 more fits on the standard days").isEqualTo(Days.STANDARD);
        job.assignDays("CHR-1", List.of(staff(1), staff(2), staff(6), staff(7), staff(8)));
        assertThat(settings.churchDays("CHR-1")).as("an assigned church is never moved").isEqualTo(Days.STANDARD);

        ServiceClient sc = new ServiceClient(); sc.setClientId("CHR-BIG");
        when(serviceClients.findByClientId("CHR-BIG")).thenReturn(Optional.of(sc));
        settings.setExempt("CHR-BIG", true, "ops");
        job.assignDays("CHR-BIG", List.of(staff(9), staff(10), staff(11), staff(12)));
        assertThat(settings.churchDays("CHR-BIG")).as("the override keeps the standard days").isEqualTo(Days.STANDARD);
        assertThat(savedClients.get("CHR-BIG").getWeeklyDay()).isNull();
        assertThatThrownBy(() -> settings.setExempt("CHR-NONE", true, "ops")).isInstanceOf(Refusal.class);
    }

    @Test @DisplayName("limit setting: default 100, whole numbers only; the plan switch turns reports off for a church")
    void limitAndPlan() {
        assertThat(settings.dailyLimit()).isEqualTo(100);
        when(platform.get(EmailReportSettingsService.LIMIT_KEY)).thenReturn(Optional.of("abc"));
        assertThat(settings.dailyLimit()).isEqualTo(100);
        settings.setDailyLimit("250", "ops");
        verify(platform).set(EmailReportSettingsService.LIMIT_KEY, "250", "ops");
        for (Object bad : new Object[] { 0, -5, "many", null }) assertThatThrownBy(() -> settings.setDailyLimit(bad, "ops")).isInstanceOf(Refusal.class);
        assertThat(settings.weatherOn()).as("the forecast is off unless switched on").isFalse();

        when(platform.get(EmailReportSettingsService.STATE_KEY)).thenReturn(Optional.of("on"));
        settings.setSubscriptions(subscriptions);
        assertThat(settings.enabledFor(A)).isTrue();
        when(subscriptions.isFeatureEnabled(A, "emailReports")).thenReturn(false);
        assertThat(settings.enabledFor(A)).as("unticked on the church's plan").isFalse();
        assertThat(SubscriptionFeatureCatalog.keyForPath("/api/email-reports/settings")).isEqualTo("emailReports");
        assertThat(SubscriptionFeatureCatalog.keyForPath("/emailReports")).isEqualTo("emailReports");
        assertThat(SubscriptionFeatureCatalog.aiFeatureKeys()).as("not an AI feature: on for every plan by default").doesNotContain("emailReports");
    }

    // ── one report a morning ────────────────────────────────────────────────

    @Test @DisplayName("only the largest report due is sent; a larger one that is empty or switched off falls through to the next")
    void largestOnly() throws Exception {
        EmailReportSettingsService s = mock(EmailReportSettingsService.class);
        EmailReportService reports = mock(EmailReportService.class);
        SubscriptionService subs = mock(SubscriptionService.class);
        ReminderSentLogRepository log = mock(ReminderSentLogRepository.class);
        when(log.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(s.state()).thenReturn("on"); when(s.enabledFor(A)).thenReturn(true); when(s.dailyLimit()).thenReturn(100);
        when(s.daysFor(eq(A), any())).thenReturn(Days.STANDARD);
        when(subs.activeAccountClientIds()).thenReturn(Set.of(A));
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(A)).thenReturn(List.of(staff(7)));
        EmailReportScheduler job = new EmailReportScheduler(s, reports, subs, users, log, mock(EmailReportRunRepository.class), clientRows, 100);
        LocalDate newYear = LocalDate.of(2027, 1, 1), sundayFirst = LocalDate.of(2026, 11, 1);

        when(reports.send(any(), eq(A), any(), any(), any(), any(), eq(false))).thenReturn(Outcome.SENT);
        assertThat(job.runFor(newYear).sent()).isEqualTo(1);
        verify(reports, times(1)).send(any(), eq(A), eq(ReportFrequency.YEARLY), any(), eq(newYear), any(), eq(false));
        verify(reports, never()).send(any(), eq(A), eq(ReportFrequency.MONTHLY), any(), eq(newYear), any(), eq(false));
        verify(reports, never()).send(any(), eq(A), eq(ReportFrequency.DAILY), any(), eq(newYear), any(), eq(false));

        when(reports.send(any(), eq(A), eq(ReportFrequency.MONTHLY), any(), eq(sundayFirst), any(), eq(false))).thenReturn(Outcome.NOT_WANTED);
        when(reports.send(any(), eq(A), eq(ReportFrequency.WEEKLY), any(), eq(sundayFirst), any(), eq(false))).thenReturn(Outcome.EMPTY);
        assertThat(job.runFor(sundayFirst).sent()).as("monthly off, weekly empty: the daily report goes").isEqualTo(1);
        ArgumentCaptor<ReportFrequency> tried = ArgumentCaptor.forClass(ReportFrequency.class);
        verify(reports, times(3)).send(any(), eq(A), tried.capture(), any(), eq(sundayFirst), any(), eq(false));
        assertThat(tried.getAllValues()).containsExactly(ReportFrequency.MONTHLY, ReportFrequency.WEEKLY, ReportFrequency.DAILY);
    }

    @Test @DisplayName("a weekly email carries the week ahead and the tip; a yearly one also last month at a glance; daily carries neither")
    void extrasInTheEmail() throws Exception {
        EmailReportAccess access = mock(EmailReportAccess.class);
        EmailReportSettingsService s = mock(EmailReportSettingsService.class);
        LoginRepository logins = mock(LoginRepository.class);
        EmailService email = mock(EmailService.class);
        EmailReportService reports = new EmailReportService(access, s, rows, builder, logins, email, users, "https://app.test");
        when(access.forUser(any(), eq(A))).thenReturn(new EmailReportAccess.Eligibility(true,
                List.of(ReportSection.EVENTS, ReportSection.GROUPS, ReportSection.INCOME), null));
        SignUp login = new SignUp(); login.setId(70); login.setUsername("pat");
        when(logins.findByClientId(anyString())).thenReturn(Optional.of(login));
        when(s.deliveryAddress(any())).thenReturn("pat@x.test");
        when(email.getChurchName(A)).thenReturn("Grace Church");
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        LocalDate thu = LocalDate.of(2026, 12, 10), newYear = LocalDate.of(2027, 1, 1);

        assertThat(reports.send(staff(7), A, ReportFrequency.WEEKLY, ReportFrequency.WEEKLY.periodFor(thu), thu, new HashMap<>(), false)).isEqualTo(Outcome.SENT);
        verify(email).sendStaffReportOrThrow(eq("pat@x.test"), eq("Grace Church: your weekly report"), html.capture(), eq(A), anyString());
        assertThat(html.getValue()).contains("The week ahead", "Christmas Concert", "$300.00", "<strong>Tip.</strong> Your login can also use Groups, which your church has not started using yet",
                "https://app.test/helpCenter", "https://app.test/ai-assistant").doesNotContain("at a glance").doesNotContain("Team One");

        reports.send(staff(7), A, ReportFrequency.YEARLY, ReportFrequency.YEARLY.periodFor(newYear), newYear, new HashMap<>(), false);
        verify(email).sendStaffReportOrThrow(eq("pat@x.test"), eq("Grace Church: your yearly report"), html.capture(), eq(A), anyString());
        assertThat(html.getValue()).contains("Here is a look back at 2026.", "$1,000.00", "December 2026 at a glance", "Income: $300.00 in 2 entries.", "New Year Service").doesNotContain("Income: Income");

        reports.send(staff(7), A, ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(thu), thu, new HashMap<>(), false);
        verify(email).sendStaffReportOrThrow(eq("pat@x.test"), eq("Grace Church: your daily report"), html.capture(), eq(A), anyString());
        assertThat(html.getValue()).contains("$100.00").doesNotContain("The week ahead").doesNotContain("Tip.");
    }

    // ── forecast ────────────────────────────────────────────────────────────

    @Test @DisplayName("forecast: church address only, read once a day, and simply absent when anything fails")
    void forecast() {
        ServiceClient sc = new ServiceClient(); sc.setClientId(A); sc.setAddressLine1("100 Main St"); sc.setCity("Olathe"); sc.setState("KS"); sc.setPinCode("66062");
        when(serviceClients.findByClientId(A)).thenReturn(Optional.of(sc));
        List<String> calls = new ArrayList<>();
        EmailReportWeather weather = new EmailReportWeather(serviceClients);
        weather.setFetch(url -> {
            calls.add(url);
            if (url.contains("census.gov")) return "{\"result\":{\"addressMatches\":[{\"coordinates\":{\"x\":-94.8191,\"y\":38.8814}}]}}";
            if (url.contains("/points/")) return "{\"properties\":{\"forecast\":\"https://api.weather.gov/gridpoints/EAX/1,2/forecast\"}}";
            return "{\"properties\":{\"periods\":[{\"name\":\"Today\",\"shortForecast\":\"Sunny <b>\",\"temperature\":45,\"temperatureUnit\":\"F\"}]}}";
        });
        LocalDate day = LocalDate.of(2026, 12, 10);
        assertThat(weather.todayFor(A, day)).isEqualTo("Weather in Olathe, today: Sunny <b>, 45\u00b0F. Source: National Weather Service.");
        assertThat(calls).hasSize(3);
        assertThat(calls.get(0)).contains("100+Main+St").doesNotContain("pat");
        assertThat(calls.get(1)).isEqualTo("https://api.weather.gov/points/38.8814,-94.8191");
        weather.todayFor(A, day);
        assertThat(calls).as("cached for the day").hasSize(3);
        weather.todayFor(A, day.plusDays(1));
        assertThat(calls).as("the address is looked up once; the forecast once a day").hasSize(5);
        assertThat(EmailReportRenderer.html("G", "", ReportFrequency.DAILY, ReportFrequency.DAILY.periodFor(day), new Report(List.of(new Block(ReportSection.INCOME, List.of("x")))),
                "u", false, new EmailReportRenderer.Extras("Sunny <b>", List.of(), List.of(), null, null))).contains("Sunny &lt;b&gt;");

        EmailReportWeather down = new EmailReportWeather(serviceClients);
        down.setFetch(url -> null);
        assertThat(down.todayFor(A, day)).isNull();
        EmailReportWeather broken = new EmailReportWeather(serviceClients);
        broken.setFetch(url -> { throw new IllegalStateException("x"); });
        assertThat(broken.todayFor(A, day)).isNull();
        sc.setCountry("India");
        EmailReportWeather abroad = new EmailReportWeather(serviceClients);
        abroad.setFetch(url -> { calls.add("abroad"); return null; });
        assertThat(abroad.todayFor(A, day)).isNull();
        assertThat(calls).doesNotContain("abroad");
        assertThat(abroad.todayFor("CHR-NONE", day)).isNull();
    }
}
