package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportBuilder.Block;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Report;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Viewer;
import com.churchgeniuspro.emailreport.EmailReportService.Outcome;
import com.churchgeniuspro.emailreport.ReportFrequency.Period;
import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportRun;
import com.churchgeniuspro.hibernate.EmailReportSetting;
import com.churchgeniuspro.hibernate.Meeting;
import com.churchgeniuspro.hibernate.MeetingType;
import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.ChurchLogoRepository;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.EmailReportClientRepository;
import com.churchgeniuspro.repository.EmailReportRunRepository;
import com.churchgeniuspro.repository.EmailReportSettingRepository;
import com.churchgeniuspro.repository.EmailSettingsRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.MeetingRepository;
import com.churchgeniuspro.repository.PromiseVerseRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.MessagingPolicy;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.TrialTestEmailService;
import com.churchgeniuspro.service.UnsubscribeService;
import com.churchgeniuspro.util.EmailActionScope;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;

import java.nio.file.Files;
import java.nio.file.Path;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 2026-12-25 — scheduled email reports, phase 2: the daily report. The content queries run
 * as real SQL against the application's own tables (created by Hibernate from the entities
 * on an in-memory database) for two churches.
 */
@DisplayName("Email reports, phase 2: daily report")
class EmailReportPhase2Test {

    static final String A = "CHR-A", B = "CHR-B";
    static final LocalDate TODAY = LocalDate.of(2026, 12, 10);          // a Thursday; "yesterday" is Wednesday 9 December
    static final Period YESTERDAY = ReportFrequency.DAILY.periodFor(TODAY);

    static ReportSchema schema;
    static JdbcTemplate jdbc;
    static final MeetingRepository meetings = mock(MeetingRepository.class);
    static EmailReportBuilder builder;

    @BeforeAll
    static void data() {
        schema = new ReportSchema();
        jdbc = new JdbcTemplate(schema.ds);
        builder = new EmailReportBuilder(new NamedParameterJdbcTemplate(schema.ds), meetings);
        String y = "TIMESTAMP '2026-12-09 10:00:00'", old = "TIMESTAMP '2026-11-01 10:00:00'", d = "DATE '2026-12-09'";
        int id = 0;
        for (String c : new String[] { A, B }) {
            int k = c.equals(A) ? 100 : 200;
            // Families: A gets 2 new families and 3 new people yesterday (+1 old, +1 deleted); B gets 1 and 1.
            int fams = c.equals(A) ? 2 : 1;
            for (int i = 0; i < fams; i++) jdbc.update("INSERT INTO family (id, app_client_id, delete_flag, inactive, created_date) VALUES (?, ?, false, false, " + y + ")", k + i, c);
            jdbc.update("INSERT INTO family (id, app_client_id, delete_flag, inactive, created_date) VALUES (?, ?, false, false, " + old + ")", k + 50, c);
            jdbc.update("INSERT INTO family (id, app_client_id, delete_flag, inactive, created_date) VALUES (?, ?, true, false, " + y + ")", k + 51, c);
            for (int i = 0; i < (c.equals(A) ? 3 : 1); i++)
                jdbc.update("INSERT INTO family_member (id, family_id, app_client_id, delete_flag, first_name, last_name, created_date) VALUES (?, ?, ?, false, 'Secret', 'Person', " + y + ")", k + i, k, c);
            // Funds and ledger
            jdbc.update("INSERT INTO main_source (id, app_client_id, source_name, delete_flag, created_date) VALUES (?, ?, 'General', false, " + old + ")", k, c);
            jdbc.update("INSERT INTO sub_source (id, app_client_id, source_name, main_source_id, delete_flag, created_date) VALUES (?, ?, 'Tithe', ?, false, " + old + ")", k, c, k);
            jdbc.update("INSERT INTO sub_source (id, app_client_id, source_name, main_source_id, delete_flag, created_date) VALUES (?, ?, 'Missions', ?, false, " + old + ")", k + 1, c, k);
            jdbc.update("INSERT INTO purpose (id, app_client_id, purpose_name, delete_flag, created_date) VALUES (?, ?, 'Utilities', false, " + old + ")", k, c);
        }
        // Church A income yesterday: 100 + 250.50 Tithe (members 100, 101), 40 Missions from a guest; one deleted; one last month. B: 9,999.
        jdbc.update("INSERT INTO income (id, app_client_id, member_id, sub_source_id, income_date, amount, delete_flag, quick_add, guest_name, created_date) VALUES "
                + "(1, 'CHR-A', 100, 100, " + d + ", 100.00, false, false, null, " + y + "), (2, 'CHR-A', 101, 100, " + d + ", 250.50, false, false, null, " + y + "), "
                + "(3, 'CHR-A', null, 101, " + d + ", 40.00, false, false, 'Donor Name', " + y + "), (4, 'CHR-A', 100, 100, " + d + ", 5000.00, true, false, null, " + y + "), "
                + "(5, 'CHR-A', 100, 100, DATE '2026-11-09', 700.00, false, false, null, " + old + "), (6, 'CHR-B', 200, 200, " + d + ", 9999.00, false, false, null, " + y + ")");
        jdbc.update("INSERT INTO expense (id, app_client_id, purpose_id, main_source_id, expense_date, amount, delete_flag, quick_add, created_date) VALUES "
                + "(1, 'CHR-A', 100, 100, " + d + ", 75.25, false, false, " + y + "), (2, 'CHR-B', 200, 200, " + d + ", 8888.00, false, false, " + y + ")");
        // Attendance: A has 3 present at Sunday Worship (1 visitor), 1 absent; B has 1.
        jdbc.update("INSERT INTO attendance_record (id, client_id, attendance_date, delete_flag, person_type, status, service_type, person_name) VALUES "
                + "(1, 'CHR-A', " + d + ", false, 'MEMBER', 'PRESENT', 'Midweek Service', 'Secret Person'), (2, 'CHR-A', " + d + ", false, 'MEMBER', 'LATE', 'Midweek Service', 'Secret Person'), "
                + "(3, 'CHR-A', " + d + ", false, 'VISITOR', 'PRESENT', 'Midweek Service', 'Secret Visitor'), (4, 'CHR-A', " + d + ", false, 'MEMBER', 'ABSENT', 'Midweek Service', 'x'), "
                + "(5, 'CHR-B', " + d + ", false, 'MEMBER', 'PRESENT', 'Their Service', 'x')");
        // Follow-ups in A: 2 created yesterday (one for pat, one for sam), 1 completed yesterday (sam's), 1 overdue (pat's).
        jdbc.update("INSERT INTO follow_up (id, client_id, title, status, assigned_to, delete_flag, created_at, updated_at, due_date) VALUES "
                + "(1, 'CHR-A', 'Call Secret Person', 'PENDING', 'pat', false, " + y + ", " + y + ", null), "
                + "(2, 'CHR-A', 'Visit', 'COMPLETED', 'sam', false, " + y + ", " + y + ", null), "
                + "(3, 'CHR-A', 'Old task', 'PENDING', 'pat', false, " + old + ", " + old + ", TIMESTAMP '2026-12-01 00:00:00'), "
                + "(4, 'CHR-B', 'Theirs', 'PENDING', 'pat', false, " + y + ", " + y + ", null)");
        // Worship team (names are allowed), prayer (count only), automations, events.
        jdbc.update("INSERT INTO worship_group (id, client_id, group_name, delete_flag) VALUES (1, 'CHR-A', 'Team One', false), (2, 'CHR-B', 'Team B', false)");
        jdbc.update("INSERT INTO worship_assignment (id, client_id, group_id, assignment_date, assignment_type, skipped, delete_flag) VALUES "
                + "(1, 'CHR-A', 1, " + d + ", 'auto', false, false), (2, 'CHR-A', 1, " + d + ", 'manual', true, false), (3, 'CHR-B', 2, " + d + ", 'auto', false, false)");
        jdbc.update("INSERT INTO worship_assignment_member (id, client_id, assignment_id, instrument_id, member_name, sort_order) VALUES "
                + "(1, 'CHR-A', 1, 1, 'Ann Lee', 1), (2, 'CHR-A', 1, 2, 'Bo Diaz', 2), (3, 'CHR-A', 2, 1, 'Skipped Person', 1), (4, 'CHR-B', 3, 1, 'Other Church', 1)");
        jdbc.update("INSERT INTO public_prayer_request (id, client_id, source, status, request_text, delete_flag, share_with_team, created_at) VALUES "
                + "(1, 'CHR-A', 'PUBLIC', 'New', 'A very private request', false, false, " + y + "), (2, 'CHR-B', 'PUBLIC', 'New', 'x', false, false, " + y + ")");
        jdbc.update("INSERT INTO workflow_definition (id, app_client_id, name, trigger_type, actions_json, enabled, owner_user_id, owner_username, run_count, delete_flag, created_at) VALUES "
                + "(1, 'CHR-A', 'First-time visitor', 'VISITOR_RECORDED', '[]', true, 7, 'pat', 2, false, " + old + ")");
        jdbc.update("INSERT INTO workflow_run (id, app_client_id, definition_id, trigger_type, event_key, status, created_at) VALUES "
                + "(1, 'CHR-A', 1, 'VISITOR_RECORDED', 'k1', 'DONE', " + y + "), (2, 'CHR-A', 1, 'VISITOR_RECORDED', 'k2', 'DONE', " + y + "), (3, 'CHR-A', 1, 'VISITOR_RECORDED', 'k3', 'SKIPPED', " + y + ")");
        jdbc.update("INSERT INTO church_event (id, app_client_id, event_name, event_date, delete_flag, accommodation_available, allow_maybe_rsvp, food_available, image_present, show_registrants, created_date) VALUES "
                + "(1, 'CHR-A', 'Youth <b>Night</b>', " + d + ", false, false, false, false, false, false, " + old + ")");
        jdbc.update("INSERT INTO event_registration (id, event_id, client_id, first_name, created_date) VALUES (1, 1, 'CHR-A', 'Secret', " + old + "), (2, 1, 'CHR-A', 'Secret', " + old + ")");
        jdbc.update("INSERT INTO payroll_run (id, app_client_id, pay_date, status, total_net, employee_count) VALUES (1, 'CHR-A', " + d + ", 'PAID', 3200.00, 2), (2, 'CHR-A', " + d + ", 'DRAFT', 999.00, 1)");
        jdbc.update("INSERT INTO pc_sermon (id, app_client_id, owner_login_id, title, preacher_name, preach_date, created_at) VALUES "
                + "(1, 'CHR-A', 70, 'Hope That Holds', 'Pastor Pat', " + d + ", " + old + "), (2, 'CHR-A', 71, 'Private Draft Of Another Pastor', 'Sam', " + d + ", " + old + ")");
    }

    @AfterAll static void close() { schema.close(); }

    @BeforeEach
    void meetingData() {
        org.mockito.Mockito.reset(meetings);
        MeetingType type = new MeetingType(); type.setTypeName("Bible Study");
        Meeting weekly = new Meeting(); weekly.setId(1); weekly.setMeetingType(type); weekly.setMeetingDate(LocalDate.of(2026, 12, 9));
        weekly.setOccurrence("One Time"); weekly.setNote("<p>Bring your <b>workbook</b>.</p>");
        when(meetings.findByAppClientIdAndDeleteFlagFalse(A)).thenReturn(List.of(weekly));
        when(meetings.findByAppClientIdAndDeleteFlagFalse(B)).thenReturn(List.of());
    }

    static final Viewer ADMIN = new Viewer(A, 7, "pat", "Admin", 70L);
    static final Viewer USER = new Viewer(A, 8, "pat", "User", 70L);

    static String text(Report r, ReportSection s) {
        for (Block b : r.blocks()) if (b.section() == s) return String.join(" | ", b.lines());
        return null;
    }

    Report all(Viewer v) { return builder.build(v, Set.of(ReportSection.values()), YESTERDAY, TODAY, new HashMap<>()); }

    // ── content ─────────────────────────────────────────────────────────────

    @Test @DisplayName("yesterday in church A: every figure matches the rows, and nothing from church B or other days")
    void dailyFigures() {
        Report r = all(ADMIN);
        assertThat(text(r, ReportSection.FAMILIES)).isEqualTo("2 new families and 3 people were added.");
        assertThat(text(r, ReportSection.INCOME)).isEqualTo("Income: $390.50 in 3 entries. | Largest: Tithe $350.50, Missions $40.00.");
        assertThat(text(r, ReportSection.EXPENSE)).isEqualTo("Expenses: $75.25 in 1 entry.");
        assertThat(text(r, ReportSection.GIVERS)).isEqualTo("2 members gave, and 1 gift came from guests or loose offering.");
        assertThat(text(r, ReportSection.ATTENDANCE)).isEqualTo("3 check-ins were recorded: Midweek Service (3). | 1 of them was a visitor.");
        assertThat(text(r, ReportSection.FOLLOW_UPS)).isEqualTo("2 follow-ups were created. | 1 follow-up was completed. | 1 open follow-up is past the due date.");
        assertThat(text(r, ReportSection.WORSHIP)).isEqualTo("Wed, Dec 9, Team One served: Ann Lee, Bo Diaz.");
        assertThat(text(r, ReportSection.PRAYER)).isEqualTo("1 new prayer request was received.");
        assertThat(text(r, ReportSection.AUTOMATIONS)).isEqualTo("The \u201cFirst-time visitor\u201d automation ran 2 times.");
        assertThat(text(r, ReportSection.EVENTS)).isEqualTo("Youth Night took place with 2 registrations.");
        assertThat(text(r, ReportSection.PAYROLL)).isEqualTo("1 payroll run had a pay date in this period: $3,200.00 net for 2 pay stubs.");
        assertThat(text(r, ReportSection.MEETINGS)).isEqualTo("Bible Study was on the calendar. | Bible Study: Bring your workbook.");
        assertThat(text(r, ReportSection.PASTORS_CORNER)).contains("Hope That Holds").doesNotContain("Another Pastor");
        // Sections with nothing yesterday are simply absent.
        assertThat(text(r, ReportSection.GROUPS)).isNull();
        assertThat(text(r, ReportSection.KIDS)).isNull();
        String everything = r.blocks().toString();
        assertThat(everything).as("people are counted, never named").doesNotContain("Secret").doesNotContain("Donor Name").doesNotContain("very private")
                .doesNotContain("9,999").doesNotContain("8,888").doesNotContain("Their Service").doesNotContain("Other Church").doesNotContain("Skipped Person")
                .doesNotContain("5,000").doesNotContain("700.00");
    }

    @Test @DisplayName("church B sees only its own rows; a day with nothing gives an empty report")
    void tenantAndEmptyDay() {
        Report b = all(new Viewer(B, 9, "pat", "Admin", null));
        assertThat(text(b, ReportSection.INCOME)).isEqualTo("Income: $9,999.00 in 1 entry.");
        assertThat(text(b, ReportSection.FAMILIES)).isEqualTo("1 new family and 1 person were added.");
        assertThat(b.blocks().toString()).doesNotContain("390.50").doesNotContain("Team One").doesNotContain("Hope That Holds");
        Period quiet = ReportFrequency.DAILY.periodFor(LocalDate.of(2026, 12, 6));
        assertThat(builder.build(ADMIN, Set.of(ReportSection.values()), quiet, LocalDate.of(2026, 12, 6), new HashMap<>()).isEmpty()).isTrue();
    }

    @Test @DisplayName("only the sections handed in are read; a User sees only follow-ups assigned to them")
    void onlyAllowedSections() {
        Report income = builder.build(ADMIN, List.of(ReportSection.INCOME), YESTERDAY, TODAY, new HashMap<>());
        assertThat(income.blocks()).extracting(Block::section).containsExactly(ReportSection.INCOME);
        assertThat(income.of(Part.ADMINISTRATIVE)).isEmpty();
        Report mine = builder.build(USER, List.of(ReportSection.FOLLOW_UPS), YESTERDAY, TODAY, new HashMap<>());
        assertThat(text(mine, ReportSection.FOLLOW_UPS)).isEqualTo("1 follow-up assigned to you was created. | 1 open follow-up assigned to you is past the due date.");
        // The shared cache never carries one login's own sections to another.
        Map<String, List<String>> cache = new HashMap<>();
        builder.build(ADMIN, Set.of(ReportSection.values()), YESTERDAY, TODAY, cache);
        assertThat(cache.keySet()).noneMatch(k -> k.contains("FOLLOW_UPS") || k.contains("PASTORS_CORNER") || k.contains("SAVED_QUESTIONS"));
        assertThat(cache.keySet()).allMatch(k -> k.startsWith(A + "|"));
        assertThat(text(builder.build(USER, List.of(ReportSection.FOLLOW_UPS, ReportSection.INCOME), YESTERDAY, TODAY, cache), ReportSection.FOLLOW_UPS))
                .contains("assigned to you");
    }

    @Test @DisplayName("a section that fails is left out and the rest of the report still builds")
    void brokenSection() {
        when(meetings.findByAppClientIdAndDeleteFlagFalse(A)).thenThrow(new IllegalStateException("down"));
        Report r = all(ADMIN);
        assertThat(text(r, ReportSection.MEETINGS)).isNull();
        assertThat(text(r, ReportSection.INCOME)).startsWith("Income: $390.50");
    }

    @Test @DisplayName("periods: yesterday, the seven days ending yesterday, last month, last year")
    void periods() {
        assertThat(YESTERDAY.from()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(YESTERDAY.to()).isEqualTo(TODAY);
        assertThat(YESTERDAY.label()).isEqualTo("Wednesday, December 9, 2026");
        Period w = ReportFrequency.WEEKLY.periodFor(TODAY);
        assertThat(w.from()).isEqualTo(LocalDate.of(2026, 12, 3)); assertThat(w.to()).isEqualTo(TODAY);
        Period m = ReportFrequency.MONTHLY.periodFor(LocalDate.of(2027, 1, 1));
        assertThat(m.from()).isEqualTo(LocalDate.of(2026, 12, 1)); assertThat(m.to()).isEqualTo(LocalDate.of(2027, 1, 1)); assertThat(m.label()).isEqualTo("December 2026");
        Period y = ReportFrequency.YEARLY.periodFor(LocalDate.of(2027, 1, 1));
        assertThat(y.from()).isEqualTo(LocalDate.of(2026, 1, 1)); assertThat(y.to()).isEqualTo(LocalDate.of(2027, 1, 1)); assertThat(y.label()).isEqualTo("2026");
    }

    // ── the email ───────────────────────────────────────────────────────────

    @Test @DisplayName("one email: church name in subject and heading, administrative first, no empty headings, everything escaped")
    void rendering() {
        Report r = new Report(List.of(new Block(ReportSection.EVENTS, List.of("Youth <script>alert(1)</script> took place.")),
                                      new Block(ReportSection.INCOME, List.of("Income: $390.50 in 3 entries."))));
        String html = EmailReportRenderer.html("Grace & Truth Church", "Pat", ReportFrequency.DAILY, YESTERDAY, r, "https://app.test/emailReports", false);
        assertThat(EmailReportRenderer.subject("Grace & Truth Church", ReportFrequency.DAILY, false)).isEqualTo("Grace & Truth Church: your daily report");
        assertThat(html).contains("Grace &amp; Truth Church", "Good morning, Pat.", "Wednesday, December 9, 2026", "https://app.test/emailReports",
                "To change or cancel the reports go to").doesNotContain("<script>").contains("&lt;script&gt;");
        assertThat(html.indexOf(">Administrative<")).isPositive().isLessThan(html.indexOf(">Accounting<"));
        String acctOnly = EmailReportRenderer.html("Grace", "", ReportFrequency.DAILY, YESTERDAY,
                new Report(List.of(new Block(ReportSection.INCOME, List.of("x")))), "u", true);
        assertThat(acctOnly).doesNotContain(">Administrative<").contains(">Accounting<", "Good morning.", "This is a sample");
    }

    // ── sending ─────────────────────────────────────────────────────────────

    final EmailReportAccess access = mock(EmailReportAccess.class);
    final EmailReportSettingsService settings = mock(EmailReportSettingsService.class);
    final EmailReportSettingRepository rows = mock(EmailReportSettingRepository.class);
    final LoginRepository logins = mock(LoginRepository.class);
    final EmailService email = mock(EmailService.class);
    final AppUserRepository users = mock(AppUserRepository.class);
    final SubscriptionService subscriptions = mock(SubscriptionService.class);
    final ReminderSentLogRepository sentLog = mock(ReminderSentLogRepository.class);
    final EmailReportRunRepository runs = mock(EmailReportRunRepository.class);
    final EmailReportClientRepository clientRows = mock(EmailReportClientRepository.class);
    final List<String> claims = new ArrayList<>();
    EmailReportService reports;

    static AppUser staff(int id, String role) {
        AppUser u = new AppUser(); u.setId(id); u.setClientId(A); u.setUserId("USR-" + id); u.setRole(role);
        u.setEnabled(true); u.setFirstName("Pat"); u.setEmail("u" + id + "@grace.test");
        return u;
    }

    void wireSending(List<ReportSection> allowed) throws Exception {
        reports = new EmailReportService(access, settings, rows, builder, logins, email, users, "https://app.test/");
        when(access.forUser(any(), eq(A))).thenReturn(new EmailReportAccess.Eligibility(true, allowed, null));
        when(rows.findByAppClientIdAndAppUserId(anyString(), any())).thenReturn(Optional.empty());
        SignUp login = new SignUp(); login.setId(70); login.setUsername("pat");
        when(logins.findByClientId(anyString())).thenReturn(Optional.of(login));
        when(settings.deliveryAddress(any())).thenAnswer(i -> ((AppUser) i.getArgument(0)).getEmail());
        when(settings.state()).thenReturn("on");
        when(settings.daysFor(anyString(), any())).thenReturn(new EmailReportSettingsService.Days(1, 15, 6, 15));   // none due on the test days
        when(settings.dailyLimit()).thenReturn(100);
        when(settings.enabledFor(A)).thenReturn(true);
        when(email.getChurchName(A)).thenReturn("Grace Church");
        when(email.sendStaffReportOrThrow(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn("SENT");
        when(subscriptions.activeAccountClientIds()).thenReturn(Set.of(A));
        when(sentLog.existsByAppClientIdAndReminderTypeAndReferenceKeyAndSentDate(anyString(), anyString(), anyString(), any()))
                .thenAnswer(i -> claims.contains(i.getArgument(0) + "/" + i.getArgument(2) + "/" + i.getArgument(3)));
        when(sentLog.saveAndFlush(any())).thenAnswer(i -> {
            ReminderSentLog r = i.getArgument(0); claims.add(r.getAppClientId() + "/" + r.getReferenceKey() + "/" + r.getSentDate()); return r; });
        org.mockito.Mockito.doAnswer(i -> { ReminderSentLog r = i.getArgument(0);
            claims.remove(r.getAppClientId() + "/" + r.getReferenceKey() + "/" + r.getSentDate()); return null; }).when(sentLog).delete(any(ReminderSentLog.class));
    }

    EmailReportScheduler scheduler(int cap) { return new EmailReportScheduler(settings, reports, subscriptions, users, sentLog, runs, clientRows, cap); }

    @Test @DisplayName("a login gets only the parts it is allowed AND has left on; both parts travel in one email")
    void partsAndSwitches() throws Exception {
        wireSending(List.of(ReportSection.FAMILIES, ReportSection.INCOME));
        AppUser u = staff(7, "Admin");
        assertThat(reports.send(u, A, ReportFrequency.DAILY, YESTERDAY, TODAY, new HashMap<>(), false)).isEqualTo(Outcome.SENT);
        org.mockito.ArgumentCaptor<String> html = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(email, times(1)).sendStaffReportOrThrow(eq("u7@grace.test"), eq("Grace Church: your daily report"), html.capture(), eq(A), eq("Grace Church"));
        assertThat(html.getValue()).contains(">Administrative<", ">Accounting<", "2 new families", "$390.50", "https://app.test/emailReports");

        EmailReportSetting off = new EmailReportSetting(); off.setAcctDaily(false);
        when(rows.findByAppClientIdAndAppUserId(A, 7)).thenReturn(Optional.of(off));
        assertThat(reports.wanted(u, A, ReportFrequency.DAILY)).containsExactly(ReportSection.FAMILIES);
        off.setAdminDaily(false);
        assertThat(reports.send(u, A, ReportFrequency.DAILY, YESTERDAY, TODAY, new HashMap<>(), false)).isEqualTo(Outcome.NOT_WANTED);

        when(access.forUser(any(), eq(A))).thenReturn(EmailReportAccess.Eligibility.none(true, "x"));
        when(rows.findByAppClientIdAndAppUserId(A, 7)).thenReturn(Optional.empty());
        assertThat(reports.send(u, A, ReportFrequency.DAILY, YESTERDAY, TODAY, new HashMap<>(), false)).as("permission removed").isEqualTo(Outcome.NOT_WANTED);
        verify(email, times(1)).sendStaffReportOrThrow(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test @DisplayName("nothing happened, or no address: no email")
    void emptyOrNoAddress() throws Exception {
        wireSending(List.of(ReportSection.KIDS));
        assertThat(reports.send(staff(7, "Admin"), A, ReportFrequency.DAILY, YESTERDAY, TODAY, new HashMap<>(), false)).isEqualTo(Outcome.EMPTY);
        when(access.forUser(any(), eq(A))).thenReturn(new EmailReportAccess.Eligibility(true, List.of(ReportSection.INCOME), null));
        org.mockito.Mockito.doReturn(null).when(settings).deliveryAddress(any());
        assertThat(reports.send(staff(7, "Admin"), A, ReportFrequency.DAILY, YESTERDAY, TODAY, new HashMap<>(), false)).isEqualTo(Outcome.NO_ADDRESS);
        verify(email, never()).sendStaffReportOrThrow(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test @DisplayName("overnight run: off sends nothing; on sends one email per login per morning, even when run twice")
    void nightlyRun() throws Exception {
        wireSending(List.of(ReportSection.INCOME));
        AppUser disabled = staff(9, "Admin"); disabled.setEnabled(false);
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(A)).thenReturn(List.of(staff(7, "Admin"), staff(8, "Accountant"), disabled));

        when(settings.state()).thenReturn("off");
        assertThat(scheduler(100).runFor(TODAY)).isEqualTo(new EmailReportScheduler.Result(0, 0, 0, 0));
        verifyNoInteractions(email, subscriptions, runs);

        when(settings.state()).thenReturn("pilot");
        when(settings.enabledFor(A)).thenReturn(false);
        assertThat(scheduler(100).runFor(TODAY).sent()).as("not a pilot church").isZero();

        when(settings.enabledFor(A)).thenReturn(true);
        EmailReportScheduler s = scheduler(100);
        assertThat(s.runFor(TODAY)).isEqualTo(new EmailReportScheduler.Result(2, 2, 0, 0));
        assertThat(s.runFor(TODAY).sent()).as("the 05:30 pass sends nothing twice").isZero();
        assertThat(scheduler(100).runFor(TODAY).sent()).as("nor does a restart").isZero();
        verify(email, times(2)).sendStaffReportOrThrow(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(email, never()).sendStaffReportOrThrow(eq("u9@grace.test"), anyString(), anyString(), anyString(), anyString());
        org.mockito.ArgumentCaptor<EmailReportRun> run = org.mockito.ArgumentCaptor.forClass(EmailReportRun.class);
        verify(runs, times(1)).save(run.capture());
        assertThat(run.getValue().getSent()).isEqualTo(2);
    }

    @Test @DisplayName("a failed send releases the claim so the retry pass sends it; one failure never stops the others")
    void failureAndRetry() throws Exception {
        wireSending(List.of(ReportSection.INCOME));
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(A)).thenReturn(List.of(staff(7, "Admin"), staff(8, "Admin")));
        when(email.sendStaffReportOrThrow(eq("u7@grace.test"), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("smtp")).thenReturn("SENT");
        EmailReportScheduler s = scheduler(100);
        assertThat(s.runFor(TODAY)).isEqualTo(new EmailReportScheduler.Result(1, 1, 0, 1));
        assertThat(s.runFor(TODAY)).isEqualTo(new EmailReportScheduler.Result(1, 1, 0, 0));
        verify(email, times(2)).sendStaffReportOrThrow(eq("u7@grace.test"), anyString(), anyString(), anyString(), anyString());
        verify(email, times(1)).sendStaffReportOrThrow(eq("u8@grace.test"), anyString(), anyString(), anyString(), anyString());
    }

    @Test @DisplayName("no more than the nightly limit leaves in one night, retry pass included")
    void nightlyLimit() throws Exception {
        wireSending(List.of(ReportSection.INCOME));
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(A)).thenReturn(List.of(staff(7, "Admin"), staff(8, "Admin"), staff(10, "Admin")));
        EmailReportScheduler s = scheduler(2);
        assertThat(s.runFor(TODAY)).isEqualTo(new EmailReportScheduler.Result(2, 2, 1, 0));
        assertThat(s.runFor(TODAY).sent()).isZero();
        verify(email, times(2)).sendStaffReportOrThrow(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test @DisplayName("sample: yesterday's report now, to the login's own address; refused with a reason when there is nothing to send")
    void sample() throws Exception {
        wireSending(List.of(ReportSection.INCOME));
        when(users.findByIdAndClientId(7, A)).thenReturn(Optional.of(staff(7, "Admin")));
        assertThat(reports.sample(A, 7, TODAY)).isEqualTo("A sample daily report is on its way to u7@grace.test.");
        verify(email).sendStaffReportOrThrow(eq("u7@grace.test"), eq("Grace Church: your daily report (sample)"), anyString(), eq(A), anyString());
        // Nothing yesterday, something in the last seven days: the weekly sample.
        assertThat(reports.sample(A, 7, LocalDate.of(2026, 12, 12))).startsWith("A sample weekly report");
        assertThatThrownBy(() -> reports.sample(A, 7, LocalDate.of(2026, 10, 1))).hasMessageContaining("Nothing was recorded");
        assertThatThrownBy(() -> reports.sample(A, 99, TODAY)).isInstanceOf(EmailReportSettingsService.Refusal.class);
    }

    // ── the mail method ─────────────────────────────────────────────────────

    @Test @DisplayName("report mail is not counted against the allowance; a Trial church's report goes only to its test address")
    void staffReportMail() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(i -> mock(MimeMessage.class));
        SubscriptionService subs = mock(SubscriptionService.class);
        UnsubscribeService unsub = mock(UnsubscribeService.class);
        EmailService svc = new EmailService(sender, mock(EmailSettingsRepository.class), mock(ChurchLogoRepository.class),
                mock(PromiseVerseRepository.class), unsub, mock(ChurchRegistrationRepository.class), subs);
        MessagingPolicy policy = mock(MessagingPolicy.class);
        svc.setMessagingPolicy(policy);

        assertThat(svc.sendStaffReportOrThrow("pat@grace.test", "s", "<p>x</p>", A, "Grace Church")).isEqualTo("SENT");
        verify(sender, times(1)).send(any(MimeMessage.class));
        verify(subs, never()).recordEmailSent(anyString());
        verify(subs, never()).canSendEmail(anyString());
        verifyNoInteractions(unsub);

        when(policy.emailBlockReason("TRIAL-1")).thenReturn("Trial accounts cannot send email.");
        assertThatThrownBy(() -> svc.sendStaffReportOrThrow("pat@grace.test", "s", "<p>x</p>", "TRIAL-1", "Grace")).isInstanceOf(IllegalStateException.class);
        verify(sender, times(1)).send(any(MimeMessage.class));

        TrialTestEmailService test = mock(TrialTestEmailService.class);
        when(test.verifiedAddress("TRIAL-1")).thenReturn("owner@test.test");
        svc.setTrialTestEmails(test);
        try (EmailActionScope scope = EmailActionScope.begin("email-reports:" + TODAY)) {
            assertThat(svc.sendStaffReportOrThrow("pat@grace.test", "s", "<p>x</p>", "TRIAL-1", "Grace")).isEqualTo("TEST");
            assertThat(svc.sendStaffReportOrThrow("sam@grace.test", "s", "<p>x</p>", "TRIAL-1", "Grace")).as("one test email per church per night").isEqualTo("SIMULATED");
        }
        verify(sender, times(2)).send(any(MimeMessage.class));
        verify(subs, never()).recordEmailSent(anyString());
    }

    @Test @DisplayName("wiring: the job runs at 02:45 and 05:30 Central and reads only; no report code writes church data")
    void wiring() throws Exception {
        Path pkg = Path.of("src/main/java/com/churchgeniuspro/emailreport");
        String builderSrc = Files.readString(pkg.resolve("EmailReportBuilder.java"));
        assertThat(builderSrc).doesNotContain("INSERT ").doesNotContain("UPDATE ").doesNotContain("DELETE ").doesNotContain(".update(");
        assertThat(builderSrc.split(":cid").length - 1).as("every statement carries the church id").isGreaterThanOrEqualTo(40);
        String job = Files.readString(pkg.resolve("EmailReportScheduler.java"));
        assertThat(job).contains("zone = \"America/Chicago\"", "scheduler.job.email-reports:0 45 2 * * *", "scheduler.job.email-reports-retry:0 30 5 * * *");
        assertThat(Files.readString(Path.of("src/main/resources/scheduler.properties"))).contains("scheduler.job.email-reports=0 45 2 * * *");
        String page = Files.readString(Path.of("src/main/resources/static/emailReports.html"));
        assertThat(page).contains("'/api/email-reports/sample'").doesNotContain("innerHTML");
    }

    @Test @DisplayName("today's meetings for the weather note: this church only, skipped dates left out, time and street as stored")
    void meetingsOnOneDay() {
        MeetingType type = new MeetingType(); type.setTypeName("Bible Study");
        Meeting m = new Meeting(); m.setId(1); m.setMeetingType(type); m.setMeetingDate(LocalDate.of(2026, 12, 9));
        m.setOccurrence("One Time"); m.setStartTime("18:30"); m.setAddress1("12 Elm St");
        org.mockito.Mockito.reset(meetings);
        when(meetings.findByAppClientIdAndDeleteFlagFalse(A)).thenReturn(List.of(m));
        when(meetings.findByAppClientIdAndDeleteFlagFalse(B)).thenReturn(List.of());
        List<EmailReportBuilder.DayMeeting> on = builder.meetingsOn(A, LocalDate.of(2026, 12, 9));
        assertThat(on).hasSize(1);
        assertThat(on.get(0).name()).isEqualTo("Bible Study");
        assertThat(on.get(0).start()).isEqualTo(java.time.LocalTime.of(18, 30));
        assertThat(on.get(0).place()).isEqualTo("12 Elm St");
        assertThat(builder.meetingsOn(A, LocalDate.of(2026, 12, 10))).isEmpty();
        assertThat(builder.meetingsOn(B, LocalDate.of(2026, 12, 9))).isEmpty();
        assertThat(EmailReportBuilder.clock("7:05")).isEqualTo(java.time.LocalTime.of(7, 5));
        assertThat(EmailReportBuilder.clock("soon")).isNull();
        org.mockito.Mockito.doThrow(new IllegalStateException("down")).when(meetings).findByAppClientIdAndDeleteFlagFalse(A);
        assertThat(builder.meetingsOn(A, LocalDate.of(2026, 12, 9))).as("a failure means no meetings are mentioned").isEmpty();
        org.mockito.Mockito.reset(meetings);
    }
}
