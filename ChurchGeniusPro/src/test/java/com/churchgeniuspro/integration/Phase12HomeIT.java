package com.churchgeniuspro.integration;

import com.churchgeniuspro.controller.FavoritesController;
import com.churchgeniuspro.home.HomeSummaryService;
import com.churchgeniuspro.hibernate.PrayerRequest;
import com.churchgeniuspro.repository.PrayerRequestRepository;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 12 (2026-12-07) on a real PostgreSQL with two churches: the home summary queries run,
 * stay inside their church, and starter Favorites are stored once per login.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase12HomeIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Phase 12 — home summary and starter Favorites on PostgreSQL (two churches)")
class Phase12HomeIT {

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

    static final String A = "CGP-P12-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");

    @Autowired HomeSummaryService home;
    @Autowired FavoritesController favorites;
    @Autowired PrayerRequestRepository prayers;
    @Autowired JdbcTemplate jdbc;

    private static MockHttpServletRequest staff(String church, String user) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", church); s.setAttribute("clientId", church);
        s.setAttribute("username", user); s.setAttribute("role", "User");
        req.setSession(s);
        return req;
    }

    @AfterAll
    void cleanUp() {
        jdbc.update("delete from user_favorite where client_id in (?, ?)", A, B);
        jdbc.update("delete from user_favorite_seed where client_id in (?, ?)", A, B);
        jdbc.update("delete from prayer_request where client_id in (?, ?)", A, B);
    }

    private void prayer(String church, String title, String status) {
        PrayerRequest p = new PrayerRequest();
        p.setClientId(church); p.setSectionId(1L); p.setTitle(title); p.setStatus(status); p.setRequesterName("Someone");
        prayers.save(p);
    }

    @Test
    @DisplayName("the three summaries run on PostgreSQL and each church sees only its own open prayer requests, newest first")
    @SuppressWarnings("unchecked")
    void summaries() throws Exception {
        prayer(A, "A first", "New"); Thread.sleep(15);
        prayer(A, "A answered", "Answered"); Thread.sleep(15);
        prayer(A, "A newest", "In Progress");
        prayer(B, "B only", "New");

        Map<String, Object> a = home.prayer(A);
        assertThat((List<Map<String, Object>>) a.get("items")).extracting(m -> m.get("title")).containsExactly("A newest", "A first");
        assertThat(a).containsEntry("open", 2L);
        assertThat((List<Map<String, Object>>) home.prayer(B).get("items")).extracting(m -> m.get("title")).containsExactly("B only");

        assertThat((List<?>) home.followUps(A, "ann", true).get("items")).isEmpty();
        assertThat(home.followUps(A, "ann", true)).containsEntry("mine", 0L).containsEntry("churchOpen", 0L);
        assertThat(home.nextService(A).get("date")).isNull();
    }

    @Test
    @DisplayName("starter Favorites are stored once per login per church; the same username in another church is separate")
    @SuppressWarnings("unchecked")
    void starterOnce() {
        Map<String, Object> first = (Map<String, Object>) favorites.starter(staff(A, "ann"), Map.of("pageIds", List.of("general/events", "admin/family", "nope"))).getBody();
        assertThat(first).containsEntry("added", 2);
        assertThat(jdbc.queryForList("select page_id from user_favorite where client_id = ? and user_ref = ? order by sort_order", String.class, A, "user:ann"))
                .containsExactly("general/events", "admin/family");

        jdbc.update("delete from user_favorite where client_id = ?", A);            // the person removes them all
        Map<String, Object> again = (Map<String, Object>) favorites.starter(staff(A, "ann"), Map.of("pageIds", List.of("general/events"))).getBody();
        assertThat(again).containsEntry("added", 0);
        assertThat(jdbc.queryForObject("select count(*) from user_favorite where client_id = ?", Integer.class, A)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from user_favorite_seed where client_id = ? and user_ref = ?", Integer.class, A, "user:ann")).isEqualTo(1);

        Map<String, Object> other = (Map<String, Object>) favorites.starter(staff(B, "ann"), Map.of("pageIds", List.of("general/attendance"))).getBody();
        assertThat(other).containsEntry("added", 1);
        assertThat(jdbc.queryForObject("select count(*) from user_favorite where client_id = ?", Integer.class, A)).isZero();
    }
}

