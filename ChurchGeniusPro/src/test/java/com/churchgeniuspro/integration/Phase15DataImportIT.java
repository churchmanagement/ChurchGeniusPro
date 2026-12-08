package com.churchgeniuspro.integration;

import com.churchgeniuspro.controller.DataImportController;
import com.churchgeniuspro.controller.ImportEtlController;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.util.AppClock;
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
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 15 (2026-12-08) on a real PostgreSQL with two churches: a church admin uploads a
 * file, matches columns, checks, imports and undoes — and can reach neither another church's
 * import nor an operator's import for its own church.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase15DataImportIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 15 — self-service people import on PostgreSQL (two churches)")
class Phase15DataImportIT {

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

    static final String A = "CGP-P15-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");

    @Autowired DataImportController imports;
    @Autowired ImportEtlController operator;
    @Autowired ServiceClientRepository clients;
    @Autowired JdbcTemplate jdbc;

    Long runA;

    static final String CSV = "First Name,Surname,E-mail,Mobile,Town,Favourite Hymn\n"
            + "Ann,Lee,ann.lee@example.test,555-0101,Olathe,Amazing Grace\n"
            + "Bob,Ray,bob.ray@example.test,555-0102,Olathe,\n"
            + "=cmd,Fox,cara.fox@example.test,555-0103,Lenexa,\n"
            + ",,not-an-email,,,\n";

    void client(String cid) {
        ServiceClient c = new ServiceClient();
        c.setClientId(cid); c.setChurchName("Church " + cid); c.setName("Pat"); c.setEmail(cid.toLowerCase() + "@church.test");
        c.setSubscriptionType("STANDARD"); c.setStatus("Active"); c.setDeleteFlag(false); c.setApproved(true);
        c.setPaymentStatus("PAID"); c.setBillingFrequency("MONTHLY"); c.setSubscriptionPrice(new BigDecimal("40.00"));
        c.setStartDate(AppClock.today().minusMonths(1)); c.setEndDate(AppClock.today().plusDays(10)); c.setCreatedDate(LocalDateTime.now());
        clients.saveAndFlush(c);
    }

    static MockHttpServletRequest as(String cid, String role) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", cid); s.setAttribute("clientId", cid); s.setAttribute("username", "admin-" + cid); s.setAttribute("role", role);
        req.setSession(s);
        return req;
    }

    static MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> body(ResponseEntity<?> r) { return (Map<String, Object>) r.getBody(); }

    int people(String cid) {
        return jdbc.queryForObject("select count(*) from family_member fm join family f on f.id = fm.family_id where f.app_client_id = ? and fm.delete_flag = false and f.delete_flag = false", Integer.class, cid);
    }

    @BeforeAll
    void seed() { client(A); client(B); }

    @AfterAll
    void cleanUp() {
        for (String cid : List.of(A, B)) {
            jdbc.update("delete from family_member where family_id in (select id from family where app_client_id = ?)", cid);
            jdbc.update("delete from family where app_client_id = ?", cid);
            for (String t : List.of("staging_family", "staging_raw", "mapping_rule", "source_column_profile", "import_file", "import_audit", "import_batch", "import_run")) {
                try { jdbc.update("delete from " + t + " where client_id = ?", cid); } catch (Exception ignored) { /* table without a client_id column */ }
            }
            jdbc.update("delete from service_client where client_id = ?", cid);
        }
    }

    @Test @Order(1)
    @DisplayName("upload: the file is read, columns are suggested from their headings, nothing is written to the church's records")
    @SuppressWarnings("unchecked")
    void upload() {
        ResponseEntity<?> res = imports.upload(file("people.csv", CSV), false, as(A, "Admin"));
        assertThat(res.getStatusCode().value()).as(String.valueOf(res.getBody())).isEqualTo(200);
        runA = ((Number) body(res).get("runId")).longValue();
        List<Map<String, Object>> mappings = (List<Map<String, Object>>) body(res).get("mappings");
        Map<String, Object> first = mappings.stream().filter(m -> "firstName".equals(m.get("targetColumn"))).findFirst().orElseThrow();
        Map<String, Object> last = mappings.stream().filter(m -> "lastName".equals(m.get("targetColumn"))).findFirst().orElseThrow();
        assertThat(first.get("sourceColumn")).isEqualTo("First Name");
        assertThat(last.get("sourceColumn")).isEqualTo("Surname");
        assertThat((List<?>) body(res).get("columns")).hasSize(6);
        assertThat(people(A)).isZero();
        Boolean ai = jdbc.queryForObject("select ai_assist from import_run where id = ?", Boolean.class, runA);
        assertThat(ai).isFalse();
        assertThat(jdbc.queryForObject("select created_by from import_run where id = ?", String.class, runA)).isEqualTo("church:admin-" + A);
    }

    @Test @Order(2)
    @DisplayName("another church, a non-admin login and an operator's import are all shut out")
    @SuppressWarnings("unchecked")
    void isolation() {
        MockHttpServletRequest b = as(B, "Admin");
        assertThat(imports.mappings(runA, b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.match(runA, Map.of("field", "city", "column", "Town"), b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.check(runA, b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.rows(runA, "all", 50, 0, b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.load(runA, b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.undo(runA, b).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.discard(runA, b).getStatusCode().value()).isEqualTo(404);
        assertThat((List<?>) body(imports.list(b)).get("runs")).isEmpty();

        for (String role : List.of("User", "Accountant", "Limited", "Member")) {
            assertThat(imports.list(as(A, role)).getStatusCode().value()).as(role).isEqualTo(403);
            assertThat(imports.upload(file("x.csv", CSV), false, as(A, role)).getStatusCode().value()).as(role).isEqualTo(403);
            assertThat(imports.load(runA, as(A, role)).getStatusCode().value()).as(role).isEqualTo(403);
        }

        // an operator's import for church A: not listed for the church, and 404 through the church's door
        MockHttpServletRequest op = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession(); s.setAttribute("serviceAdminId", 1); op.setSession(s);
        Long opRun = ((Number) ((Map<String, Object>) operator.createRun(new java.util.HashMap<>(Map.of("clientId", A, "sourceLabel", "operator")), op).getBody().get("run")).get("id")).longValue();
        assertThat(imports.mappings(opRun, as(A, "Admin")).getStatusCode().value()).isEqualTo(404);
        assertThat(imports.discard(opRun, as(A, "Admin")).getStatusCode().value()).isEqualTo(404);
        List<Map<String, Object>> mine = (List<Map<String, Object>>) body(imports.list(as(A, "Admin"))).get("runs");
        assertThat(mine).extracting(m -> ((Number) m.get("id")).longValue()).containsExactly(runA);

        // and a church session still cannot use the operator's own endpoints
        assertThat(operator.listRuns(A, as(A, "Admin")).getStatusCode().value()).isEqualTo(401);
    }

    @Test @Order(3)
    @DisplayName("match, check, import, then undo: three people in, the blank row refused, and undo removes exactly what was added")
    @SuppressWarnings("unchecked")
    void importAndUndo() {
        MockHttpServletRequest a = as(A, "Admin");
        assertThat(imports.match(runA, Map.of("field", "email", "column", "E-mail"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.match(runA, Map.of("field", "phone", "column", "Mobile"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.match(runA, Map.of("field", "city", "column", "Town"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.match(runA, Map.of("field", "nonsense", "column", "Town"), as(A, "Admin")).getStatusCode().value()).isEqualTo(400);

        ResponseEntity<?> checked = imports.check(runA, a);
        assertThat(checked.getStatusCode().value()).as(String.valueOf(checked.getBody())).isEqualTo(200);
        Map<String, Object> sum = (Map<String, Object>) body(checked).get("summary");
        assertThat(sum).containsEntry("total", 4).containsEntry("error", 1);
        assertThat(((Number) sum.get("valid")).intValue() + ((Number) sum.get("warn")).intValue()).isEqualTo(3);
        assertThat(people(A)).isZero();                                         // checking writes nothing

        ResponseEntity<?> loaded = imports.load(runA, as(A, "Admin"));
        assertThat(loaded.getStatusCode().value()).as(String.valueOf(loaded.getBody())).isEqualTo(200);
        assertThat(people(A)).isEqualTo(3);
        assertThat(people(B)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from family_member fm join family f on f.id = fm.family_id where f.app_client_id = ? and fm.first_name = '=cmd'", Integer.class, A)).isEqualTo(1);

        assertThat(imports.undo(runA, as(B, "Admin")).getStatusCode().value()).isEqualTo(404);
        assertThat(people(A)).isEqualTo(3);
        ResponseEntity<?> undone = imports.undo(runA, as(A, "Admin"));
        assertThat(undone.getStatusCode().value()).as(String.valueOf(undone.getBody())).isEqualTo(200);
        assertThat(people(A)).isZero();
    }

    @Test @Order(4)
    @DisplayName("limits and file types; the same file twice needs a deliberate yes")
    void limits() {
        MockHttpServletRequest a = as(A, "Admin");
        assertThat(imports.upload(file("people.pdf", CSV), false, a).getStatusCode().value()).isEqualTo(400);
        assertThat(imports.upload(new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]), false, as(A, "Admin")).getStatusCode().value()).isEqualTo(400);
        assertThat(imports.upload(new MockMultipartFile("file", "big.csv", "text/csv", new byte[(int) DataImportController.MAX_BYTES + 1]), false, as(A, "Admin")).getStatusCode().value()).isEqualTo(400);
        StringBuilder many = new StringBuilder("First Name,Last Name\n");
        for (int i = 0; i <= DataImportController.MAX_ROWS; i++) many.append("P").append(i).append(",Lee\n");
        ResponseEntity<?> over = imports.upload(file("many.csv", many.toString()), false, as(A, "Admin"));
        assertThat(over.getStatusCode().value()).isEqualTo(400);
        assertThat(String.valueOf(body(over).get("message"))).contains("5001 rows");
        assertThat(imports.upload(file("people.csv", CSV), false, as(A, "Admin")).getStatusCode().value()).isEqualTo(409);   // already uploaded
        assertThat(imports.upload(file("people.csv", CSV), true, as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(people(A)).isZero();
    }

    @Test @Order(5)
    @DisplayName("duplicates: a person already in the records is skipped by default; only Skip or Import as new can be chosen; existing records are not changed")
    @SuppressWarnings("unchecked")
    void duplicates() {
        // put the three people in (the re-upload from the limits test is run number two of this file)
        Long first = ((Number) ((List<Map<String, Object>>) body(imports.list(as(A, "Admin"))).get("runs")).stream()
                .filter(m -> "PROFILED".equals(m.get("status")) || "MAPPED".equals(m.get("status"))).findFirst().orElseThrow().get("id")).longValue();
        for (String[] m : new String[][] { { "email", "E-mail" }, { "phone", "Mobile" }, { "city", "Town" } })
            assertThat(imports.match(first, Map.of("field", m[0], "column", m[1]), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.check(first, as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.load(first, as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(people(A)).isEqualTo(3);
        String cityBefore = jdbc.queryForObject("select fm.city from family f join family_member fm on fm.family_id = f.id where f.app_client_id = ? and fm.first_name = 'Ann' and fm.delete_flag = false", String.class, A);

        String second = "First Name,Surname,E-mail,Town\nAnn,Lee,ann.lee@example.test,Somewhere Else\nDee,New,dee.new@example.test,Olathe\n";
        ResponseEntity<?> up = imports.upload(file("more-people.csv", second), false, as(A, "Admin"));
        assertThat(up.getStatusCode().value()).as(String.valueOf(up.getBody())).isEqualTo(200);
        Long run2 = ((Number) body(up).get("runId")).longValue();
        assertThat(imports.match(run2, Map.of("field", "email", "column", "E-mail"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(imports.match(run2, Map.of("field", "city", "column", "Town"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        Map<String, Object> sum = (Map<String, Object>) body(imports.check(run2, as(A, "Admin"))).get("summary");
        assertThat(sum).containsEntry("total", 2).containsEntry("new", 1);

        List<Map<String, Object>> dups = (List<Map<String, Object>>) body(imports.rows(run2, "duplicates", 50, 0, as(A, "Admin"))).get("rows");
        assertThat(dups).hasSize(1);
        Long rowId = ((Number) dups.get(0).get("id")).longValue();
        for (String bad : List.of("UPDATE", "MERGE", "", "drop table")) {
            assertThat(imports.decide(run2, rowId, Map.of("action", bad), as(A, "Admin")).getStatusCode().value()).as(bad).isEqualTo(400);
        }
        assertThat(imports.decide(first, rowId, Map.of("action", "SKIP"), as(A, "Admin")).getStatusCode().value()).isEqualTo(404);      // the row is not in that import
        assertThat(imports.decide(run2, rowId, Map.of("action", "SKIP"), as(B, "Admin")).getStatusCode().value()).isEqualTo(404);       // another church
        assertThat(imports.decide(run2, rowId, Map.of("action", "SKIP"), as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        imports.skipUndecided(run2, as(A, "Admin"));

        assertThat(imports.load(run2, as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(people(A)).isEqualTo(4);                                     // only Dee was added
        assertThat(jdbc.queryForObject("select fm.city from family f join family_member fm on fm.family_id = f.id where f.app_client_id = ? and fm.first_name = 'Ann' and fm.delete_flag = false", String.class, A)).isEqualTo(cityBefore);

        assertThat(imports.undo(run2, as(A, "Admin")).getStatusCode().value()).isEqualTo(200);
        assertThat(people(A)).isEqualTo(3);                                     // the first import's people are untouched
    }
}
