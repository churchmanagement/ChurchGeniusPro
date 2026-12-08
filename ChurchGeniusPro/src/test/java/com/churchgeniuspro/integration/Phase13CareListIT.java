package com.churchgeniuspro.integration;

import com.churchgeniuspro.care.CareListScheduler;
import com.churchgeniuspro.care.CareListService;
import com.churchgeniuspro.care.CareListService.Access;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.AttendanceVisitor;
import com.churchgeniuspro.hibernate.CareListSubscription;
import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.FollowUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.AttendanceVisitorRepository;
import com.churchgeniuspro.repository.CareListSubscriptionRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.FamilyRepository;
import com.churchgeniuspro.repository.FollowUpRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Phase 13 (2026-12-08) on a real PostgreSQL with two churches: the care-list queries run,
 * each church sees only its own people, and the Monday email goes once to the login that asked.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase13CareListIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Phase 13 — weekly care list on PostgreSQL (two churches)")
class Phase13CareListIT {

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

    static final String A = "CGP-P13-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    static final LocalDate MON = LocalDate.of(2026, 12, 28);      // a Monday; the coming week crosses into January
    static final Access ALL = new Access(true, true, true, true);

    @Autowired CareListService care;
    @Autowired CareListScheduler scheduler;
    @Autowired FamilyRepository familyRepo;
    @Autowired FamilyMemberRepository memberRepo;
    @Autowired AttendanceVisitorRepository visitorRepo;
    @Autowired FollowUpRepository followUpRepo;
    @Autowired AppUserRepository userRepo;
    @Autowired CareListSubscriptionRepository subs;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean EmailService email;
    @MockitoBean SubscriptionService plan;

    final Map<String, Integer> ids = new HashMap<>();
    final Map<String, Integer> familyIds = new HashMap<>();
    final Map<String, Long> visitors = new HashMap<>();
    Integer annA, annB;

    FamilyMember member(Family f, String first, Integer bMonth, Integer bDay) {
        FamilyMember m = new FamilyMember(); m.setFamily(f); m.setFirstName(first); m.setLastName("Lee"); m.setRole("Adult");
        m.setBirthdayMonth(bMonth); m.setBirthdayDay(bDay);
        m = memberRepo.save(m);
        ids.put(first, m.getId());
        return m;
    }

    void snapshot(String cid, Integer memberId, int att90, LocalDate last, int g90, int g365, int prior) {
        jdbc.update("INSERT INTO member_engagement_snapshot (app_client_id, member_id, snapshot_date, attendance_30, attendance_90, attendance_365, last_attended, "
                + "gifts_90, gifts_365, gifts_prior_365, groups_count, serving, signal, created_at) VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, 0, false, 'WATCH', ?)",
                cid, memberId, MON.minusDays(1), att90, att90, last, g90, g365, prior, LocalDateTime.now());
    }

    Long visitor(String cid, String name, LocalDate first) {
        AttendanceVisitor v = new AttendanceVisitor(); v.setClientId(cid); v.setName(name);
        v.setFirstVisitDate(first); v.setLastVisitDate(first); v.setVisitCount(1);
        Long id = visitorRepo.save(v).getId();
        visitors.put(name, id);
        return id;
    }

    void followUp(String cid, String type, Long linkedId, String status) {
        FollowUp f = new FollowUp(); f.setClientId(cid); f.setTitle("it"); f.setLinkedType(type); f.setLinkedId(linkedId); f.setStatus(status);
        followUpRepo.save(f);
    }

    Integer login(String cid, String role) {
        AppUser u = new AppUser(); u.setUserId("STF-" + cid); u.setClientId(cid); u.setRole(role); u.setFirstName("Ann"); u.setLastName(cid);
        u.setEmail("ann." + cid.toLowerCase() + "@example.test"); u.setEnabled(true);
        return userRepo.save(u).getId();
    }

    @BeforeAll
    void seed() {
        for (String cid : List.of(A, B)) {
            Family f = new Family(); f.setAppClientId(cid); f = familyRepo.save(f); familyIds.put(cid, f.getId());
            String t = cid.equals(A) ? "A" : "B";
            FamilyMember missed = member(f, t + "Missed", null, null);
            FamilyMember here   = member(f, t + "Here", 12, 30);               // birthday Wednesday
            FamilyMember giver  = member(f, t + "Giver", 1, 3);                // birthday next Sunday, in January
            FamilyMember later  = member(f, t + "Later", 1, 5);                // eight days away → not listed
            FamilyMember gone   = member(f, t + "Gone", 12, 29);               // inactive → never listed
            gone.setInactive(true); memberRepo.save(gone);
            snapshot(cid, missed.getId(), 6, MON.minusDays(30), 3, 9, 9);
            snapshot(cid, here.getId(), 9, MON.minusDays(1), 2, 8, 8);
            snapshot(cid, giver.getId(), 9, MON.minusDays(1), 0, 5, 5);
            snapshot(cid, later.getId(), 0, null, 0, 0, 0);
            snapshot(cid, gone.getId(), 9, MON.minusDays(40), 0, 5, 5);
            visitor(cid, t + " New Guest", MON.minusDays(6));
            Long contacted = visitor(cid, t + " Contacted Guest", MON.minusDays(5));
            followUp(cid, "VISITOR", contacted, "COMPLETED");
            visitor(cid, t + " Old Guest", MON.minusDays(15));
        }
        followUp(A, "MEMBER", ids.get("AMissed").longValue(), "PENDING");
        // a follow-up in church B that happens to point at church A's guest id must not hide A's guest
        followUp(B, "VISITOR", visitors.get("A New Guest"), "PENDING");
        annA = login(A, "Admin");
        annB = login(B, "Admin");
    }

    @AfterAll
    void cleanUp() {
        jdbc.update("delete from care_list_subscription where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from reminder_sent_log where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from follow_up where client_id in (?, ?)", A, B);
        jdbc.update("delete from attendance_visitor where client_id in (?, ?)", A, B);
        jdbc.update("delete from member_engagement_snapshot where app_client_id in (?, ?)", A, B);
        jdbc.update("delete from app_user where client_id in (?, ?)", A, B);
        for (Integer fid : familyIds.values()) {
            jdbc.update("delete from family_member where family_id = ?", fid);
            jdbc.update("delete from family where id = ?", fid);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> names(Map<String, Object> list, String group) {
        return ((List<Map<String, Object>>) ((Map<String, Object>) list.get(group)).get("items")).stream().map(m -> m.get("name")).toList();
    }

    @Test
    @DisplayName("the four groups on PostgreSQL: each church sees only its own people; inactive members and contacted guests are left out")
    @SuppressWarnings("unchecked")
    void groups() {
        Map<String, Object> a = care.list(A, ALL, MON);
        assertThat(names(a, "missed")).containsExactly("AMissed Lee");
        assertThat(((List<Map<String, Object>>) ((Map<String, Object>) a.get("missed")).get("items")).get(0)).containsEntry("followUpOpen", true);
        assertThat(names(a, "giving")).containsExactly("AGiver Lee");
        assertThat(names(a, "guests")).containsExactly("A New Guest");
        assertThat(names(a, "dates")).containsExactly("AHere Lee", "AGiver Lee");
        assertThat(a).containsEntry("snapshotDate", MON.minusDays(1).toString());

        Map<String, Object> b = care.list(B, ALL, MON);
        assertThat(names(b, "missed")).containsExactly("BMissed Lee");
        assertThat(((List<Map<String, Object>>) ((Map<String, Object>) b.get("missed")).get("items")).get(0)).containsEntry("followUpOpen", false);
        assertThat(names(b, "guests")).containsExactly("B New Guest");

        assertThat(care.counts(A, new Access(true, true, false, true), MON)).containsExactlyInAnyOrderEntriesOf(Map.of("missed", 1, "guests", 1, "dates", 2));
        assertThat(care.list("CGP-P13-NOBODY", ALL, MON).get("snapshotDate")).isNull();
    }

    @Test
    @DisplayName("Monday email: only the login that asked, once per Monday; a disabled login gets nothing")
    void mondayEmail() throws Exception {
        when(plan.isAccountActive(anyString())).thenReturn(true);
        when(plan.isFeatureEnabled(anyString(), anyString())).thenReturn(true);
        CareListSubscription s = new CareListSubscription(); s.setAppClientId(A); s.setAppUserId(annA); s.setCreatedAt(LocalDateTime.now());
        subs.save(s);
        // a row that names church B's login under church A must not send anything
        CareListSubscription cross = new CareListSubscription(); cross.setAppClientId(A); cross.setAppUserId(annB); cross.setCreatedAt(LocalDateTime.now());
        subs.save(cross);

        scheduler.runFor(MON);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(email, times(1)).sendOrgEmailOrThrow(eq("ann." + A.toLowerCase() + "@example.test"), anyString(), html.capture(), eq(A));
        verify(email, times(1)).sendOrgEmailOrThrow(any(), any(), any(), any());
        assertThat(html.getValue()).contains("<strong>1</strong> regular attender has").contains("<strong>2</strong> birthdays and anniversaries are")
                .doesNotContain("Lee").doesNotContain("Guest<");

        scheduler.runFor(MON);                                                   // second run the same Monday
        verify(email, times(1)).sendOrgEmailOrThrow(any(), any(), any(), any());

        jdbc.update("update app_user set enabled = false where id = ?", annA);
        scheduler.runFor(MON.plusDays(7));
        verify(email, times(1)).sendOrgEmailOrThrow(any(), any(), any(), any());
    }
}
