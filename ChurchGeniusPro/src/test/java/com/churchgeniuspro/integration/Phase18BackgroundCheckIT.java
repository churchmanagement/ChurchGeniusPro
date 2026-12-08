package com.churchgeniuspro.integration;

import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.VolunteerProfile;
import com.churchgeniuspro.hibernate.VolunteerProfileRole;
import com.churchgeniuspro.hibernate.VolunteerRole;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.FamilyRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.repository.VolunteerProfileRepository;
import com.churchgeniuspro.repository.VolunteerProfileRoleRepository;
import com.churchgeniuspro.repository.VolunteerRoleRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.volunteer.BackgroundCheckReminderScheduler;
import com.churchgeniuspro.volunteer.BackgroundCheckService;
import com.churchgeniuspro.volunteer.BackgroundCheckService.CheckException;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Candidate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * Phase 18 (2026-12-08) on a real PostgreSQL with two churches: recording checks, the
 * "requires a cleared check" rule in schedule suggestions, and the expiry reminder.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase18BackgroundCheckIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 18 — background-check tracking on PostgreSQL (two churches)")
class Phase18BackgroundCheckIT {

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

    static final String A = "CGP-P18-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 8), SUNDAY = LocalDate.of(2026, 12, 13);

    @Autowired BackgroundCheckService checks;
    @Autowired VolunteerSchedulingService scheduling;
    @Autowired FamilyRepository families;
    @Autowired FamilyMemberRepository members;
    @Autowired VolunteerRoleRepository roles;
    @Autowired VolunteerProfileRepository profiles;
    @Autowired VolunteerProfileRoleRepository profileRoles;
    @Autowired ReminderSentLogRepository sentLog;
    @Autowired NamedParameterJdbcTemplate named;
    @Autowired JdbcTemplate jdbc;

    final Map<String, Integer> id = new HashMap<>();
    final Map<String, Integer> familyIds = new HashMap<>();
    Long kidsA, greeterA, kidsB;

    int person(Family f, String cid, String first, Long... roleIds) {
        FamilyMember m = new FamilyMember(); m.setFamily(f); m.setFirstName(first); m.setLastName("Lee"); m.setRole("Adult");
        m = members.save(m);
        id.put(first, m.getId());
        VolunteerProfile p = new VolunteerProfile(); p.setAppClientId(cid); p.setFamilyMemberId(m.getId()); p.setStatus("Active");
        p = profiles.save(p);
        for (Long roleId : roleIds) {
            VolunteerProfileRole pr = new VolunteerProfileRole(); pr.setAppClientId(cid); pr.setVolunteerProfileId(p.getId()); pr.setRoleId(roleId); pr.setAssignedAt(LocalDateTime.now());
            profileRoles.save(pr);
        }
        return m.getId();
    }

    Long role(String cid, String name) {
        VolunteerRole r = new VolunteerRole(); r.setAppClientId(cid); r.setRoleName(name);
        return roles.save(r).getId();
    }

    List<String> offered(String cid, Long roleId, LocalDate date) {
        return scheduling.candidates(cid, roleId, date).stream().map(Candidate::name).sorted().toList();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> row(String cid, String first) {
        return ((List<Map<String, Object>>) checks.overview(cid, TODAY).get("volunteers")).stream()
                .filter(v -> v.get("memberId").equals(id.get(first))).findFirst().orElseThrow();
    }

    @BeforeAll
    void seed() {
        Family fa = new Family(); fa.setAppClientId(A); fa = families.save(fa); familyIds.put(A, fa.getId());
        Family fb = new Family(); fb.setAppClientId(B); fb = families.save(fb); familyIds.put(B, fb.getId());
        kidsA = role(A, "Kids"); greeterA = role(A, "Greeter"); kidsB = role(B, "Kids");
        for (String n : List.of("Clear", "Forever", "Lapsed", "Soon", "Waiting", "Flagged", "None")) person(fa, A, n, kidsA, greeterA);
        person(fb, B, "Bea", kidsB);
    }

    @AfterAll
    void cleanUp() {
        for (String cid : List.of(A, B)) {
            for (String t : List.of("volunteer_background_check", "volunteer_profile_role", "volunteer_profile", "volunteer_role", "reminder_sent_log"))
                jdbc.update("delete from " + t + " where app_client_id = ?", cid);
            jdbc.update("delete from app_user where client_id = ?", cid);
        }
        for (Integer fid : familyIds.values()) {
            jdbc.update("delete from family_member where family_id = ?", fid);
            jdbc.update("delete from family where id = ?", fid);
        }
    }

    @Test @Order(1)
    @DisplayName("before anything is recorded: everyone is Not started, no role requires a check, suggestions are unchanged")
    @SuppressWarnings("unchecked")
    void untouched() {
        Map<String, Object> o = checks.overview(A, TODAY);
        assertThat((List<Map<String, Object>>) o.get("volunteers")).hasSize(7).allMatch(v -> "NOT_STARTED".equals(v.get("status")));
        assertThat((List<Map<String, Object>>) o.get("roles")).hasSize(2).allMatch(r -> Boolean.FALSE.equals(r.get("required")));
        assertThat(jdbc.queryForObject("select requires_background_check from volunteer_role where id = ?", Boolean.class, kidsA)).isNull();
        assertThat(offered(A, kidsA, SUNDAY)).hasSize(7);
    }

    @Test @Order(2)
    @DisplayName("recording: one row per person, updated in place; expired is worked out; another church's person is refused")
    void record() {
        checks.save(A, id.get("Clear"), "REQUESTED", "Acme", null, null, null, "it", TODAY);
        checks.save(A, id.get("Clear"), "CLEARED", "Acme", TODAY.minusDays(10), TODAY.plusYears(2), "ok", "it", TODAY);
        checks.save(A, id.get("Forever"), "CLEARED", null, TODAY.minusYears(1), null, null, "it", TODAY);
        checks.save(A, id.get("Lapsed"), "CLEARED", null, TODAY.minusYears(3), TODAY.minusDays(1), null, "it", TODAY);
        checks.save(A, id.get("Soon"), "CLEARED", null, TODAY.minusYears(2), SUNDAY.plusDays(3), null, "it", TODAY);
        checks.save(A, id.get("Waiting"), "IN_PROGRESS", null, null, null, null, "it", TODAY);
        checks.save(A, id.get("Flagged"), "NEEDS_REVIEW", null, TODAY.minusDays(2), null, null, "it", TODAY);
        assertThat(jdbc.queryForObject("select count(*) from volunteer_background_check where app_client_id = ?", Integer.class, A)).isEqualTo(6);
        assertThat(row(A, "Clear")).containsEntry("status", "CLEARED").containsEntry("provider", "Acme").containsEntry("expiringSoon", false);
        assertThat(row(A, "Lapsed")).containsEntry("status", "EXPIRED").containsEntry("storedStatus", "CLEARED");
        assertThat(row(A, "Soon")).containsEntry("status", "CLEARED").containsEntry("expiringSoon", true);
        assertThat(row(A, "None")).containsEntry("status", "NOT_STARTED");
        assertThat(checks.expiringSoon(A, TODAY)).extracting(m -> m.get("name")).containsExactly("Soon Lee");

        assertThatThrownBy(() -> checks.save(B, id.get("Clear"), "CLEARED", null, TODAY, null, null, "it", TODAY)).isInstanceOf(CheckException.class);
        assertThatThrownBy(() -> checks.save(A, id.get("Bea"), "CLEARED", null, TODAY, null, null, "it", TODAY)).isInstanceOf(CheckException.class);
        assertThat(row(B, "Bea")).containsEntry("status", "NOT_STARTED");
        assertThat(jdbc.queryForObject("select count(*) from volunteer_background_check where app_client_id = ?", Integer.class, B)).isZero();
    }

    @Test @Order(3)
    @DisplayName("a role that requires a check offers only people cleared and current on that date; other roles and churches are unchanged")
    void scheduleRule() {
        assertThatThrownBy(() -> checks.setRoleRequirement(B, kidsA, true)).isInstanceOf(CheckException.class);     // not their role
        assertThat(offered(A, kidsA, SUNDAY)).hasSize(7);
        checks.setRoleRequirement(A, kidsA, true);
        assertThat(offered(A, kidsA, SUNDAY)).containsExactly("Clear Lee", "Forever Lee", "Soon Lee");
        assertThat(offered(A, kidsA, SUNDAY.plusDays(7))).containsExactly("Clear Lee", "Forever Lee");            // Soon's check has run out by then
        assertThat(offered(A, greeterA, SUNDAY)).hasSize(7);                                                        // Greeter does not require one
        assertThat(offered(B, kidsB, SUNDAY)).containsExactly("Bea Lee");                                           // church B's Kids role is its own
        checks.setRoleRequirement(A, kidsA, false);
        assertThat(offered(A, kidsA, SUNDAY)).hasSize(7);
        checks.setRoleRequirement(A, kidsA, true);
    }

    @Test @Order(4)
    @DisplayName("reminder: one email per admin, once per expiry date, only for an active church with Volunteer Scheduling")
    void reminder() throws Exception {
        for (String[] u : new String[][] { { A, "admin", "Admin", "true" }, { A, "user", "User", "true" }, { A, "off", "Admin", "false" }, { B, "badmin", "Admin", "true" } })
            jdbc.update("insert into app_user (id, user_id, client_id, first_name, last_name, email, role, enabled, email_verified, delete_flag, created_date) "
                    + "values (nextval('app_user_id_seq'), ?, ?, 'T', 'T', ?, ?, ?, true, false, now())",
                    u[1] + "-" + u[0], u[0], u[1] + "@" + u[0].toLowerCase() + ".test", u[2], Boolean.parseBoolean(u[3]));
        EmailService email = mock(EmailService.class);
        SubscriptionService subs = mock(SubscriptionService.class);
        BackgroundCheckReminderScheduler job = new BackgroundCheckReminderScheduler(named, checks, sentLog, email, subs);

        when(subs.isAccountActive(A)).thenReturn(false);
        job.runFor(TODAY);
        verify(email, never()).sendOrgEmailOrThrow(anyString(), anyString(), anyString(), eq(A));

        when(subs.isAccountActive(A)).thenReturn(true);
        when(subs.isFeatureEnabled(A, "volunteers")).thenReturn(true);
        job.runFor(TODAY);
        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class), html = ArgumentCaptor.forClass(String.class);
        verify(email, times(1)).sendOrgEmailOrThrow(to.capture(), eq("Background checks expiring soon"), html.capture(), eq(A));
        assertThat(to.getValue()).startsWith("admin@");                                  // not the User login, not the disabled Admin
        assertThat(html.getValue()).contains("Soon Lee").doesNotContain("Lapsed").doesNotContain("Clear Lee");

        job.runFor(TODAY.plusDays(1));                                                   // already announced for this expiry date
        verify(email, times(1)).sendOrgEmailOrThrow(anyString(), anyString(), anyString(), eq(A));

        checks.save(A, id.get("Soon"), "CLEARED", null, TODAY, TODAY.plusDays(20), null, "it", TODAY);     // renewed with a new expiry date → announced again
        job.runFor(TODAY.plusDays(1));
        verify(email, times(2)).sendOrgEmailOrThrow(anyString(), anyString(), anyString(), eq(A));
        verify(email, never()).sendOrgEmailOrThrow(anyString(), anyString(), anyString(), eq(B));
    }
}
