package com.churchgeniuspro.integration;

import com.churchgeniuspro.service.AiSavedQuestionService;
import com.churchgeniuspro.service.AiSavedQuestionService.Owner;
import com.churchgeniuspro.service.AiSavedQuestionService.SavedQuestionException;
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

/** 2026-12-08: saved questions of the Genius Assistant on a real PostgreSQL — private to each login, in each church. */
@EnabledIf("com.churchgeniuspro.integration.GeniusSavedQuestionsIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Genius Assistant saved questions on PostgreSQL (two churches, two logins)")
class GeniusSavedQuestionsIT {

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

    static final String A = "CGP-SQ-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");

    @Autowired AiSavedQuestionService service;
    @Autowired JdbcTemplate jdbc;

    @AfterAll
    void cleanUp() { for (String cid : List.of(A, B)) jdbc.update("delete from ai_saved_question where app_client_id = ?", cid); }

    @Test
    @DisplayName("save, list, change and delete — each login sees and changes only its own, in its own church")
    void roundTrip() {
        Owner ann = new Owner(A, "ann"), bob = new Owner(A, "bob"), annB = new Owner(B, "ann");
        Map<String, Object> first = service.save(ann, "Record an income of $500 for Sunday offerings");
        service.save(ann, "Who has a birthday this week?");
        service.save(bob, "Go to Families");
        service.save(annB, "Same username, other church");
        assertThat(service.list(ann)).extracting(m -> m.get("question")).containsExactly("Who has a birthday this week?", "Record an income of $500 for Sunday offerings");
        assertThat(service.list(bob)).extracting(m -> m.get("question")).containsExactly("Go to Families");
        assertThat(service.list(annB)).extracting(m -> m.get("question")).containsExactly("Same username, other church");
        assertThatThrownBy(() -> service.save(ann, "record an income of $500 for sunday offerings")).isInstanceOf(SavedQuestionException.class);

        long id = ((Number) first.get("id")).longValue();
        assertThatThrownBy(() -> service.update(bob, id, "bob changes ann's")).isInstanceOf(SavedQuestionException.class);
        assertThatThrownBy(() -> service.delete(annB, id)).isInstanceOf(SavedQuestionException.class);
        service.update(ann, id, "Record an income of $200 for Sunday offerings");
        assertThat(service.list(ann)).extracting(m -> m.get("question")).contains("Record an income of $200 for Sunday offerings").doesNotContain("Record an income of $500 for Sunday offerings");
        service.delete(ann, id);
        assertThat(service.list(ann)).hasSize(1);
        assertThat(service.list(bob)).hasSize(1);
        assertThat(service.list(annB)).hasSize(1);
    }
}
