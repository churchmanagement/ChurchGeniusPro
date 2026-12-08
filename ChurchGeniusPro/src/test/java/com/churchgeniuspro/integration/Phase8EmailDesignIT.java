package com.churchgeniuspro.integration;

import com.churchgeniuspro.emaildesign.EmailDesignService;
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
 * Saved email designs on a real PostgreSQL with two churches (phase 8, 2026-12-07):
 * the new table as Hibernate creates it, a design large enough to hold a picture,
 * and that one church can never see, replace or delete the other's.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase8EmailDesignIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Phase 8 — saved email designs on PostgreSQL (two churches)")
class Phase8EmailDesignIT {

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

    static final String A = "CGP-P8-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");

    @Autowired EmailDesignService designs;
    @Autowired JdbcTemplate jdbc;

    private static String design(String headline) {
        // ~1.3 MB of picture data: a design with a real photo must fit the column.
        String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
        byte[] big = new byte[1_000_000];
        System.arraycopy(java.util.Base64.getDecoder().decode(png), 0, big, 0, 16);
        return "{\"accent\":\"#225588\",\"blocks\":[{\"type\":\"heading\",\"text\":\"" + headline + "\"},"
                + "{\"type\":\"image\",\"src\":\"data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(big) + "\"}]}";
    }

    @AfterAll
    void cleanUp() {
        jdbc.update("delete from email_design where app_client_id in (?, ?)", A, B);
    }

    @Test
    @DisplayName("save, list, open, replace and delete stay inside the church; the list never carries the design itself")
    void twoChurches() {
        Long a1 = ((Number) designs.save(null, "Harvest", design("A harvest"), A, "ann").get("id")).longValue();
        designs.save(null, "Advent", design("A advent"), A, "ann");
        Long b1 = ((Number) designs.save(null, "Harvest", design("B harvest"), B, "bob").get("id")).longValue();

        List<Map<String, Object>> listA = designs.list(A);
        assertThat(listA).extracting(m -> m.get("name")).containsExactlyInAnyOrder("Harvest", "Advent");
        assertThat(listA.get(0)).containsOnlyKeys("id", "name", "updatedAt");
        assertThat(designs.list(B)).extracting(m -> m.get("name")).containsExactly("Harvest");

        String opened = (String) designs.get(a1, A).get("design");
        assertThat(opened).contains("A harvest").hasSizeGreaterThan(1_300_000);

        assertThatThrownBy(() -> designs.get(a1, B)).hasMessageContaining("not found");
        assertThatThrownBy(() -> designs.save(a1, "Taken", design("B wrote this"), B, "bob")).hasMessageContaining("not found");
        assertThatThrownBy(() -> designs.delete(a1, B)).hasMessageContaining("not found");
        assertThat((String) designs.get(a1, A).get("design")).contains("A harvest");

        designs.save(a1, "Harvest 2027", design("A harvest again"), A, "amy");
        Map<String, Object> row = jdbc.queryForMap("select name, app_client_id, updated_by, created_at <= updated_at as ordered from email_design where id = ?", a1);
        assertThat(row).containsEntry("name", "Harvest 2027").containsEntry("app_client_id", A)
                .containsEntry("updated_by", "amy").containsEntry("ordered", true);
        assertThat(jdbc.queryForObject("select count(*) from email_design where app_client_id = ?", Integer.class, A)).isEqualTo(2);

        designs.delete(a1, A);
        assertThat(designs.list(A)).extracting(m -> m.get("name")).containsExactly("Advent");
        assertThat((String) designs.get(b1, B).get("design")).contains("B harvest");
    }

    @Test
    @DisplayName("the migration script's table matches what the app uses")
    void migrationMatches() {
        List<String> cols = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'email_design' order by column_name", String.class);
        assertThat(cols).containsExactly("app_client_id", "created_at", "design_json", "id", "name", "updated_at", "updated_by");
        assertThat(jdbc.queryForObject(
                "select data_type from information_schema.columns where table_name = 'email_design' and column_name = 'design_json'", String.class))
                .isEqualTo("text");
    }
}
