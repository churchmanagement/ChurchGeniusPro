package com.churchgeniuspro.integration;

import com.churchgeniuspro.controller.WorshipPlanningController;
import com.churchgeniuspro.util.AppClock;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** 2027-01-02 — Extend Schedule on PostgreSQL: earlier rows byte-identical, and people extending at once add no duplicates. */
@EnabledIf("com.churchgeniuspro.integration.WorshipExtendIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "app.base-url=http://localhost")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Worship Extend Schedule on PostgreSQL")
class WorshipExtendIT {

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
        POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine"); POSTGRES.start();
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl); r.add("spring.datasource.username", POSTGRES::getUsername); r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static final String A = "CGP-WEXT-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    @Autowired WorshipPlanningController controller;
    @Autowired JdbcTemplate jdbc;
    LocalDate last;

    static MockHttpServletRequest as(String cid) {
        MockHttpServletRequest req = new MockHttpServletRequest(); MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", cid); s.setAttribute("username", "u"); s.setAttribute("role", "Admin"); req.setSession(s); return req;
    }
    static Long id(ResponseEntity<?> r) { return ((Number) ((Map<?, ?>) r.getBody()).get("id")).longValue(); }

    /** A group with one instrument, three people in rotation, and six saved weeks (the last one edited by hand). */
    @SuppressWarnings("unchecked")
    long group(String cid, String name) {
        long g = id(controller.createGroup(Map.of("groupName", name), as(cid)));
        long i = id(controller.createInstrument(Map.of("groupId", g, "instrumentName", "Drums"), as(cid)));
        for (int n = 1; n <= 3; n++) controller.createMember(Map.<String, Object>of("instrumentId", i, "memberName", "P" + n, "rotationOrder", n), as(cid));
        LocalDate start = AppClock.today().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        last = start.plusWeeks(5);
        for (Map<String, Object> row : (List<Map<String, Object>>) controller.autoAssign(Map.of("groupId", g, "dayOfWeek", 7,
                "startDate", start.toString(), "weeks", 6, "startOrder", 1), as(cid)).getBody()) {
            String who = row.get("assignmentDate").equals(last.toString()) ? "Edited"
                    : (String) ((List<Map<String, Object>>) ((List<Map<String, Object>>) row.get("slots")).get(0).get("members")).get(0).get("memberName");
            controller.saveAssignment(Map.of("groupId", g, "assignmentDate", row.get("assignmentDate"), "assignmentType", "auto",
                    "members", List.of(Map.of("instrumentId", i, "memberName", who, "sortOrder", 0))), as(cid));
        }
        return g;
    }
    List<String> rows(long group, LocalDate through) {
        return jdbc.queryForList("SELECT a::text || coalesce(string_agg(m::text, ';' ORDER BY m.id), '') FROM worship_assignment a "
                + "LEFT JOIN worship_assignment_member m ON m.assignment_id = a.id WHERE a.group_id = ? AND a.assignment_date <= ? GROUP BY a.id, a ORDER BY a.id",
                String.class, group, through);
    }

    @Test
    @DisplayName("adds the next dates only; every earlier row and person is byte-identical; the other church is untouched")
    void insertOnly() {
        long b = group(B, "Team"), a = group(A, "Team");
        List<String> before = rows(a, LocalDate.of(2999, 1, 1)), other = rows(b, LocalDate.of(2999, 1, 1));
        assertThat(before).hasSize(6);
        ResponseEntity<?> r = controller.extendSchedule(Map.of("groupId", a, "weeks", 3, "lastDate", last.toString()), as(A));
        assertThat(r.getStatusCode().value()).as(String.valueOf(r.getBody())).isEqualTo(200);
        assertThat(rows(a, last)).isEqualTo(before);
        assertThat(rows(b, LocalDate.of(2999, 1, 1))).isEqualTo(other);
        assertThat(jdbc.queryForList("SELECT a.assignment_date || ' ' || m.member_name || ' ' || a.assignment_type FROM worship_assignment a JOIN worship_assignment_member m "
                + "ON m.assignment_id = a.id WHERE a.group_id = ? AND a.assignment_date > ? ORDER BY 1", String.class, a, last))
                .containsExactly(last.plusWeeks(1) + " P1 auto", last.plusWeeks(2) + " P2 auto", last.plusWeeks(3) + " P3 auto");
        assertThat(controller.extendSchedule(Map.of("groupId", b, "weeks", 1, "lastDate", last.toString()), as(A)).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    @DisplayName("eight people press Add at the same moment: one succeeds, no duplicate dates, no half-saved set")
    void concurrent() throws Exception {
        long g = group(A, "Busy");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> all = new ArrayList<>();
        for (int n = 0; n < 8; n++) all.add(pool.submit(() -> {
            go.await();
            try { return controller.extendSchedule(Map.of("groupId", g, "weeks", 4, "lastDate", last.toString()), as(A)).getStatusCode().value(); }
            catch (org.springframework.dao.DataIntegrityViolationException e) { return 409; }   // GlobalExceptionHandler answers 409
        }));
        go.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : all) codes.add(f.get(60, TimeUnit.SECONDS));
        pool.shutdown();
        assertThat(codes).filteredOn(c -> c == 200).hasSize(1);
        assertThat(codes).filteredOn(c -> c == 409).hasSize(7);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worship_assignment WHERE group_id = ?", Integer.class, g)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worship_assignment_member m JOIN worship_assignment a ON a.id = m.assignment_id WHERE a.group_id = ?", Integer.class, g)).isEqualTo(10);
    }
}
