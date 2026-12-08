package com.churchgeniuspro.integration;

import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.VolunteerAssignment;
import com.churchgeniuspro.hibernate.VolunteerProfile;
import com.churchgeniuspro.hibernate.VolunteerProfileRole;
import com.churchgeniuspro.hibernate.VolunteerRole;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.FamilyRepository;
import com.churchgeniuspro.repository.VolunteerAssignmentRepository;
import com.churchgeniuspro.repository.VolunteerProfileRepository;
import com.churchgeniuspro.repository.VolunteerProfileRoleRepository;
import com.churchgeniuspro.repository.VolunteerRoleRepository;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Need;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Pick;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.SchedulingException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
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

/**
 * Phase 16 (2026-12-08) on a real PostgreSQL with two churches: fair suggestions, unavailable
 * dates, saving a schedule, and replacing someone who declined — each church on its own.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase16VolunteerSchedulingIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 16 — volunteer auto-scheduling on PostgreSQL (two churches)")
class Phase16VolunteerSchedulingIT {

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

    static final String A = "CGP-P16-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 8), SUNDAY = LocalDate.of(2026, 12, 13);

    @Autowired VolunteerSchedulingService scheduling;
    @Autowired FamilyRepository families;
    @Autowired FamilyMemberRepository members;
    @Autowired VolunteerRoleRepository roles;
    @Autowired VolunteerProfileRepository profiles;
    @Autowired VolunteerProfileRoleRepository profileRoles;
    @Autowired VolunteerAssignmentRepository assignments;
    @Autowired JdbcTemplate jdbc;

    final Map<String, Integer> id = new HashMap<>();
    final Map<String, Integer> familyIds = new HashMap<>();
    Long greeterA, soundA, greeterB;

    int person(Family f, String cid, String first, Long roleId, String status) {
        FamilyMember m = new FamilyMember(); m.setFamily(f); m.setFirstName(first); m.setLastName("Lee"); m.setRole("Adult");
        m = members.save(m);
        id.put(first, m.getId());
        if (roleId != null) {
            VolunteerProfile p = new VolunteerProfile(); p.setAppClientId(cid); p.setFamilyMemberId(m.getId()); p.setStatus(status);
            p = profiles.save(p);
            VolunteerProfileRole pr = new VolunteerProfileRole(); pr.setAppClientId(cid); pr.setVolunteerProfileId(p.getId()); pr.setRoleId(roleId); pr.setAssignedAt(LocalDateTime.now());
            profileRoles.save(pr);
        }
        return m.getId();
    }

    Long role(String cid, String name, Integer cap) {
        VolunteerRole r = new VolunteerRole(); r.setAppClientId(cid); r.setRoleName(name); r.setMaxCapacity(cap);
        return roles.save(r).getId();
    }

    Long assigned(String cid, int memberId, Long roleId, LocalDate date, String status) {
        VolunteerAssignment a = new VolunteerAssignment(); a.setAppClientId(cid); a.setFamilyMemberId(memberId); a.setRoleId(roleId);
        a.setEventDate(date); a.setAssignmentStatus(status); a.setCreatedAt(LocalDateTime.now());
        return assignments.save(a).getId();
    }

    @BeforeAll
    void seed() {
        Family fa = new Family(); fa.setAppClientId(A); fa = families.save(fa); familyIds.put(A, fa.getId());
        Family fb = new Family(); fb.setAppClientId(B); fb = families.save(fb); familyIds.put(B, fb.getId());
        greeterA = role(A, "Greeter", 3); soundA = role(A, "Sound", null); greeterB = role(B, "Greeter", null);
        person(fa, A, "Busy", greeterA, "Active");          // served three times lately
        person(fa, A, "Recent", greeterA, "Active");        // served once, last week
        person(fa, A, "Older", greeterA, "Active");         // served once, five weeks ago
        person(fa, A, "Never", greeterA, "Active");         // never served
        person(fa, A, "Away", greeterA, "Active");          // unavailable that Sunday
        person(fa, A, "Retired", greeterA, "Inactive");     // profile not active
        person(fa, A, "Booked", greeterA, "Active");        // already serving that Sunday
        person(fa, A, "Unlisted", null, "Active");          // no volunteer profile
        int gone = person(fa, A, "Gone", greeterA, "Active");
        jdbc.update("update family_member set delete_flag = true where id = ?", gone);
        VolunteerProfile both = profiles.findAll().stream().filter(p -> p.getFamilyMemberId().equals(id.get("Never"))).findFirst().orElseThrow();
        VolunteerProfileRole pr = new VolunteerProfileRole(); pr.setAppClientId(A); pr.setVolunteerProfileId(both.getId()); pr.setRoleId(soundA); pr.setAssignedAt(LocalDateTime.now());
        profileRoles.save(pr);                              // Never can also do Sound
        for (int w = 1; w <= 3; w++) assigned(A, id.get("Busy"), greeterA, SUNDAY.minusWeeks(w), "confirmed");
        assigned(A, id.get("Recent"), greeterA, SUNDAY.minusWeeks(1), "confirmed");
        assigned(A, id.get("Older"), greeterA, SUNDAY.minusWeeks(5), "confirmed");
        assigned(A, id.get("Never"), greeterA, SUNDAY.minusWeeks(2), "declined");      // a decline is not serving
        assigned(A, id.get("Booked"), soundA, SUNDAY, "pending");
        scheduling.addBlockout(A, id.get("Away"), SUNDAY.minusDays(2), SUNDAY.plusDays(2), "holiday", "it", TODAY);
        person(fb, B, "Bea", greeterB, "Active");
    }

    @AfterAll
    void cleanUp() {
        for (String cid : List.of(A, B)) {
            for (String t : List.of("volunteer_blockout", "volunteer_assignment", "volunteer_profile_role", "volunteer_profile", "volunteer_role"))
                jdbc.update("delete from " + t + " where app_client_id = ?", cid);
        }
        for (Integer fid : familyIds.values()) {
            jdbc.update("delete from family_member where family_id = ?", fid);
            jdbc.update("delete from family where id = ?", fid);
        }
    }

    @SuppressWarnings("unchecked")
    static List<Object> names(Map<String, Object> role, String key) {
        return ((List<Map<String, Object>>) role.get(key)).stream().map(m -> m.get("name")).toList();
    }

    @Test @Order(1)
    @DisplayName("suggestions: qualified, active, free that day — fewest recent turns first, then longest since serving; nothing is written")
    @SuppressWarnings("unchecked")
    void suggest() {
        long before = assignments.count();
        Map<String, Object> out = scheduling.suggest(A, SUNDAY, List.of(new Need(greeterA, 2), new Need(soundA, 1)), TODAY);
        List<Map<String, Object>> r = (List<Map<String, Object>>) out.get("roles");
        assertThat(names(r.get(0), "suggested")).containsExactly("Never Lee", "Older Lee");
        assertThat(names(r.get(0), "alternates")).containsExactly("Recent Lee", "Busy Lee");      // Away, Retired, Booked, Gone, Unlisted never appear
        assertThat(r.get(0)).containsEntry("unfilled", 0).containsEntry("alreadyServing", 0);
        // Never was taken for Greeter, and Booked is already serving Sound → nobody left for Sound
        assertThat(names(r.get(1), "suggested")).isEmpty();
        assertThat(r.get(1)).containsEntry("unfilled", 1).containsEntry("alreadyServing", 1);
        assertThat(assignments.count()).isEqualTo(before);

        // capacity 3: asking for 5 offers 3 and says so
        Map<String, Object> five = ((List<Map<String, Object>>) scheduling.suggest(A, SUNDAY, List.of(new Need(greeterA, 5)), TODAY).get("roles")).get(0);
        assertThat((List<?>) five.get("suggested")).hasSize(3);
        assertThat(five).containsEntry("overCapacity", true);

        // the other church sees only its own volunteer, and cannot use church A's role
        assertThat(names(((List<Map<String, Object>>) scheduling.suggest(B, SUNDAY, List.of(new Need(greeterB, 3)), TODAY).get("roles")).get(0), "suggested")).containsExactly("Bea Lee");
        assertThatThrownBy(() -> scheduling.suggest(B, SUNDAY, List.of(new Need(greeterA, 1)), TODAY)).isInstanceOf(SchedulingException.class).hasMessageContaining("role");
        assertThatThrownBy(() -> scheduling.suggest(A, TODAY.minusDays(1), List.of(new Need(greeterA, 1)), TODAY)).isInstanceOf(SchedulingException.class);
        assertThatThrownBy(() -> scheduling.suggest(A, SUNDAY, List.of(new Need(greeterA, 0)), TODAY)).isInstanceOf(SchedulingException.class);
    }

    @Test @Order(2)
    @DisplayName("saving: pending assignments for the chosen people; a pick that no longer passes is skipped and reported")
    @SuppressWarnings("unchecked")
    void apply() {
        Map<String, Object> out = scheduling.apply(A, SUNDAY, null, "Sunday Service", "9:00 AM", List.of(
                new Pick(greeterA, id.get("Never")), new Pick(greeterA, id.get("Older")),
                new Pick(greeterA, id.get("Away")),              // unavailable
                new Pick(greeterA, id.get("Never")),             // twice
                new Pick(greeterA, id.get("Unlisted"))), TODAY); // not a volunteer for the role
        assertThat(out).containsEntry("created", 2);
        assertThat((List<?>) out.get("skipped")).hasSize(3);
        List<Map<String, Object>> rows = jdbc.queryForList("select family_member_id, assignment_status, event_label, shift_time, notification_sent, replaces_assignment_id "
                + "from volunteer_assignment where app_client_id = ? and event_date = ? and role_id = ? order by id", A, SUNDAY, greeterA);
        assertThat(rows).hasSize(2).allSatisfy(m -> assertThat(m).containsEntry("assignment_status", "pending").containsEntry("event_label", "Sunday Service")
                .containsEntry("shift_time", "9:00 AM").containsEntry("notification_sent", false).containsEntry("replaces_assignment_id", null));
        // another church cannot schedule church A's people
        Map<String, Object> cross = scheduling.apply(B, SUNDAY, null, null, null, List.of(new Pick(greeterB, id.get("Recent"))), TODAY);
        assertThat(cross).containsEntry("created", 0);
        // capacity 3: two are in; one more fits, the next does not
        Map<String, Object> more = scheduling.apply(A, SUNDAY, null, null, null, List.of(new Pick(greeterA, id.get("Recent")), new Pick(greeterA, id.get("Busy"))), TODAY);
        assertThat(more).containsEntry("created", 1);
        assertThat(((List<Map<String, Object>>) more.get("skipped")).get(0).get("reason").toString()).contains("full");
    }

    @Test @Order(3)
    @DisplayName("decline and replace: the declined slot is listed with who could step in; one replacement per slot; a replacement that declines is listed in turn")
    @SuppressWarnings("unchecked")
    void declineAndReplace() {
        Long neverSunday = jdbc.queryForObject("select id from volunteer_assignment where app_client_id = ? and event_date = ? and family_member_id = ?", Long.class, A, SUNDAY, id.get("Never"));
        assertThat(scheduling.needsReplacement(A, TODAY)).isEmpty();           // the old decline two weeks ago is in the past
        assertThatThrownBy(() -> scheduling.replace(A, neverSunday, null, TODAY)).hasMessageContaining("declined");
        jdbc.update("update volunteer_assignment set assignment_status = 'declined' where id = ?", neverSunday);

        List<Map<String, Object>> open = scheduling.needsReplacement(A, TODAY);
        assertThat(open).hasSize(1);
        assertThat(open.get(0)).containsEntry("declinedBy", "Never Lee").containsEntry("roleName", "Greeter").containsEntry("eventDate", SUNDAY.toString());
        assertThat(names(open.get(0), "candidates")).containsExactly("Busy Lee");          // everyone else is serving, away or has been asked
        assertThat(scheduling.needsReplacement(B, TODAY)).isEmpty();
        assertThatThrownBy(() -> scheduling.replace(B, neverSunday, null, TODAY)).hasMessageContaining("not found");
        assertThatThrownBy(() -> scheduling.replace(A, neverSunday, id.get("Away"), TODAY)).hasMessageContaining("not available");

        Map<String, Object> done = scheduling.replace(A, neverSunday, null, TODAY);
        assertThat(done).containsEntry("name", "Busy Lee");
        Long newId = ((Number) done.get("assignmentId")).longValue();
        Map<String, Object> row = jdbc.queryForMap("select assignment_status, event_label, shift_time, role_id, replaces_assignment_id from volunteer_assignment where id = ?", newId);
        assertThat(row).containsEntry("assignment_status", "pending").containsEntry("event_label", "Sunday Service").containsEntry("shift_time", "9:00 AM")
                .containsEntry("role_id", greeterA).containsEntry("replaces_assignment_id", neverSunday);
        assertThat(scheduling.needsReplacement(A, TODAY)).isEmpty();
        assertThatThrownBy(() -> scheduling.replace(A, neverSunday, null, TODAY)).hasMessageContaining("already");

        jdbc.update("update volunteer_assignment set assignment_status = 'declined' where id = ?", newId);
        List<Map<String, Object>> again = scheduling.needsReplacement(A, TODAY);
        assertThat(again).hasSize(1);
        assertThat(again.get(0)).containsEntry("declinedBy", "Busy Lee").containsEntry("assignmentId", newId);
        assertThat((List<?>) again.get(0).get("candidates")).isEmpty();
        assertThatThrownBy(() -> scheduling.replace(A, newId, null, TODAY)).hasMessageContaining("Nobody else");
    }

    @Test @Order(4)
    @DisplayName("unavailable dates: validated, per church, and a member can remove only their own")
    void blockouts() {
        assertThatThrownBy(() -> scheduling.addBlockout(A, id.get("Older"), SUNDAY, SUNDAY.minusDays(1), null, "it", TODAY)).hasMessageContaining("before");
        assertThatThrownBy(() -> scheduling.addBlockout(A, id.get("Older"), TODAY.minusDays(9), TODAY.minusDays(8), null, "it", TODAY)).hasMessageContaining("passed");
        assertThatThrownBy(() -> scheduling.addBlockout(A, id.get("Older"), SUNDAY, SUNDAY.plusDays(400), null, "it", TODAY)).hasMessageContaining("year");
        assertThatThrownBy(() -> scheduling.addBlockout(B, id.get("Older"), SUNDAY, null, null, "it", TODAY)).hasMessageContaining("not found");   // not that church's person
        Long mine = scheduling.addBlockout(A, id.get("Older"), SUNDAY.plusWeeks(1), null, null, "member:" + id.get("Older"), TODAY).getId();
        assertThat(scheduling.candidates(A, greeterA, SUNDAY.plusWeeks(1))).extracting(c -> c.name()).doesNotContain("Older Lee", "Away Lee".substring(0, 0) + "Retired Lee");
        assertThatThrownBy(() -> scheduling.removeBlockout(A, mine, id.get("Recent"))).hasMessageContaining("not found");     // someone else's
        assertThatThrownBy(() -> scheduling.removeBlockout(B, mine, null)).hasMessageContaining("not found");                // another church
        scheduling.removeBlockout(A, mine, id.get("Older"));
        assertThat(scheduling.candidates(A, greeterA, SUNDAY.plusWeeks(1))).extracting(c -> c.name()).contains("Older Lee");
    }
}
