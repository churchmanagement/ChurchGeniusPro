package com.churchgeniuspro.integration;

import com.churchgeniuspro.hibernate.WorshipChart;
import com.churchgeniuspro.hibernate.WorshipSong;
import com.churchgeniuspro.repository.WorshipSongRepository;
import com.churchgeniuspro.worship.WorshipChartService;
import com.churchgeniuspro.worship.WorshipChartService.ChartException;
import com.churchgeniuspro.worship.WorshipChartService.Usage;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 17 (2026-12-08) on a real PostgreSQL with two churches: charts are per church, set-list
 * titles are matched loosely, and the usage report counts each song once per service date.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase17WorshipChartIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 17 — chord charts and CCLI on PostgreSQL (two churches)")
class Phase17WorshipChartIT {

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

    static final String A = "CGP-P17-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    @Autowired WorshipChartService charts;
    @Autowired WorshipSongRepository songs;
    @Autowired JdbcTemplate jdbc;

    Long graceA;

    void line(String cid, long group, String date, String schedule, String title, boolean heading, boolean deleted) {
        WorshipSong s = new WorshipSong(); s.setClientId(cid); s.setGroupId(group); s.setServiceDate(date == null ? null : LocalDate.parse(date));
        s.setScheduleType(schedule); s.setSongTitle(title); s.setHeading(heading); s.setSortOrder(1); s.setDeleteFlag(deleted);
        songs.save(s);
    }

    @BeforeAll
    void seed() {
        line(A, 1, "2026-11-01", "auto", "Amazing Grace", false, false);
        line(A, 2, "2026-11-01", "auto", "amazing  grace.", false, false);        // another group, same day → one use
        line(A, 1, "2026-11-01", "manual", "AMAZING GRACE", false, false);        // the manual schedule, same day → still one use
        line(A, 1, "2026-11-15", "auto", "Amazing Grace", false, false);
        line(A, 1, "2026-12-06", "auto", "Amazing Grace", false, false);
        line(A, 1, "2026-12-06", "auto", "How Great Thou Art", false, false);
        line(A, 1, "2026-12-06", "auto", "Opening Songs", true, false);           // a heading, not a song
        line(A, 1, "2026-12-06", "auto", "Deleted Song", false, true);
        line(A, 1, null, "auto", "Library Song", false, false);                   // the group's undated library
        line(A, 1, "2027-01-03", "auto", "Next Year Song", false, false);         // outside the period
        line(B, 1, "2026-12-06", "auto", "Amazing Grace", false, false);
        line(B, 1, "2026-12-06", "auto", "B Only Song", false, false);
    }

    @AfterAll
    void cleanUp() {
        jdbc.update("delete from worship_chart where client_id in (?, ?)", A, B);
        jdbc.update("delete from worship_song where client_id in (?, ?)", A, B);
    }

    @Test @Order(1)
    @DisplayName("charts are stored per church; the same title is one song however it is typed; another church cannot read or change it")
    @SuppressWarnings("unchecked")
    void library() {
        WorshipChart c = charts.save(A, null, "Amazing Grace", "22025", "John Newton", "Public Domain", "G", "A[G]mazing [C]grace", "ann");
        graceA = c.getId();
        assertThat(charts.byTitle(A, "  amazing   GRACE. ").getId()).isEqualTo(graceA);
        assertThat(charts.byTitle(A, "Amazing Grace (My Chains Are Gone)")).isNull();
        assertThat(charts.byTitle(B, "Amazing Grace")).isNull();
        assertThatThrownBy(() -> charts.get(B, graceA)).isInstanceOf(ChartException.class);
        assertThatThrownBy(() -> charts.delete(B, graceA)).isInstanceOf(ChartException.class);
        assertThatThrownBy(() -> charts.save(B, graceA, "Amazing Grace", null, null, null, null, null, "bob")).isInstanceOf(ChartException.class);
        assertThatThrownBy(() -> charts.save(A, null, "AMAZING GRACE", null, null, null, null, null, "ann")).hasMessageContaining("already");
        // the database itself also refuses a second row for the same church and title
        assertThatThrownBy(() -> jdbc.update("insert into worship_chart (client_id, title, title_key, updated_at) values (?, 'x', 'amazing grace', now())", A))
                .isInstanceOf(DataIntegrityViolationException.class);
        // church B can have its own chart for the same title
        charts.save(B, null, "Amazing Grace", null, null, null, "D", null, "bob");

        Map<String, Object> lib = charts.library(A, TODAY);
        assertThat((List<Map<String, Object>>) lib.get("charts")).hasSize(1).first().satisfies(m ->
                assertThat(m).containsEntry("title", "Amazing Grace").containsEntry("hasChart", true).doesNotContainKey("chart"));
        assertThat((List<String>) lib.get("withoutChart")).containsExactly("How Great Thou Art", "Next Year Song");   // no heading, no deleted line, no undated library line
        assertThat((List<String>) charts.library(B, TODAY).get("withoutChart")).containsExactly("B Only Song");
    }

    @Test @Order(2)
    @DisplayName("usage: once per service date, headings and deleted lines left out, period ends included, CCLI details attached, most used first")
    void usage() {
        List<Usage> rows = charts.usage(A, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 6));
        assertThat(rows).extracting(Usage::title, Usage::times, Usage::ccliNumber).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Amazing Grace", 3, "22025"),
                org.assertj.core.groups.Tuple.tuple("How Great Thou Art", 1, null));
        assertThat(rows.get(0).dates()).containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 6));
        assertThat(rows.get(0).author()).isEqualTo("John Newton");
        assertThat(charts.usage(A, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 12, 5))).extracting(Usage::times).containsExactly(1);   // only Nov 15
        assertThat(charts.usage(B, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 31))).extracting(Usage::title).containsExactly("Amazing Grace", "B Only Song");
        assertThat(charts.usage("CGP-P17-NOBODY", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty();
    }

    @Test @Order(3)
    @DisplayName("deleting a chart removes only the chart: the set lists and the usage count stay")
    void delete() {
        long lines = songs.count();
        charts.delete(A, graceA);
        assertThat(charts.byTitle(A, "Amazing Grace")).isNull();
        assertThat(charts.byTitle(B, "Amazing Grace")).isNotNull();
        assertThat(songs.count()).isEqualTo(lines);
        List<Usage> rows = charts.usage(A, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 6));
        assertThat(rows.get(0).times()).isEqualTo(3);
        assertThat(rows.get(0).ccliNumber()).isNull();
    }
}
