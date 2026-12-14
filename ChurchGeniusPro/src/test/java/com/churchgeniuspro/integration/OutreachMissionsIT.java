package com.churchgeniuspro.integration;

import com.churchgeniuspro.controller.NavHiddenController;
import com.churchgeniuspro.outreach.AiOutreachAnswerService;
import com.churchgeniuspro.outreach.OutreachService;
import com.churchgeniuspro.outreach.OutreachService.DistributionInput;
import com.churchgeniuspro.outreach.OutreachService.OutreachException;
import com.churchgeniuspro.outreach.OutreachService.RepeatException;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Outreach &amp; Missions and the per-login hidden menu items (2026-12-13) on a real PostgreSQL
 * with two churches: every list, total and removal stays inside its own church.
 */
@EnabledIf("com.churchgeniuspro.integration.OutreachMissionsIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Outreach & Missions on PostgreSQL (two churches)")
class OutreachMissionsIT {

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

    static final long T = System.currentTimeMillis();
    static final String A = "CGP-OM-ITA-" + T, B = A.replace("ITA", "ITB");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 13);
    static final List<String> TABLES = List.of("outreach_stock_move", "outreach_stock_item", "outreach_distribution", "outreach_program",
            "missions_support", "missions_partner", "mission_trip_participant", "mission_trip");

    @Autowired OutreachService svc;
    @Autowired AiOutreachAnswerService ai;
    @Autowired NavHiddenController nav;
    @Autowired JdbcTemplate jdbc;

    Long pantryA, benevolenceA, pantryB, cansA;

    @AfterAll
    void cleanUp() {
        for (String cid : List.of(A, B)) {
            for (String t : TABLES) jdbc.update("delete from " + t + " where app_client_id = ?", cid);
            jdbc.update("delete from user_nav_hidden where client_id = ?", cid);
        }
    }

    static BigDecimal bd(String v) { return new BigDecimal(v); }

    static DistributionInput give(Long program, String date, String category, String qty, String value, Integer households, Integer individuals,
                                  String ref, Long stockItem, boolean confirm) {
        return new DistributionInput(program, LocalDate.parse(date), category, "Grocery boxes", qty == null ? null : bd(qty), "boxes",
                value == null ? null : bd(value), households, individuals, 4, bd("6.5"), ref, stockItem, confirm);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> totals(Map<String, Object> impact) { return (Map<String, Object>) impact.get("totals"); }

    @Test @Order(1)
    @DisplayName("programs: created per church, names unique inside a church, and listed only for their own church")
    void programs() {
        pantryA = ((Number) svc.saveProgram(A, null, "Food Pantry", "FOOD_PANTRY", "Thursdays", "Outreach Fund", 30, null, "ann").get("id")).longValue();
        benevolenceA = ((Number) svc.saveProgram(A, null, "Benevolence", "BENEVOLENCE", null, null, null, null, "ann").get("id")).longValue();
        pantryB = ((Number) svc.saveProgram(B, null, "Food Pantry", "FOOD_PANTRY", null, null, null, null, "bob").get("id")).longValue();   // same name, other church
        assertThatThrownBy(() -> svc.saveProgram(A, null, "food pantry", "FOOD_PANTRY", null, null, null, null, "ann")).isInstanceOf(OutreachException.class).hasMessageContaining("already a program");
        assertThatThrownBy(() -> svc.saveProgram(A, null, "X", "NOPE", null, null, null, null, "ann")).hasMessageContaining("kind of program");
        assertThatThrownBy(() -> svc.saveProgram(B, pantryA, "Hijack", "OTHER", null, null, null, null, "bob")).hasMessageContaining("not found");
        assertThat(svc.programs(A)).extracting(m -> m.get("name")).containsExactly("Benevolence", "Food Pantry");
        assertThat(svc.programs(B)).extracting(m -> m.get("name")).containsExactly("Food Pantry");
        assertThat(svc.programs(A).get(1)).containsEntry("repeatDays", 30).containsEntry("typeLabel", "Food Pantry").containsEntry("active", true);
    }

    @Test @Order(2)
    @DisplayName("distributions: saved as counts, the waiting period warns on a repeated reference label, and another church's program is refused")
    void distributions() {
        svc.saveDistribution(A, null, give(pantryA, "2026-11-05", "FOOD", "40", "800.00", 38, 96, "A-17", null, false), "ann", TODAY);
        svc.saveDistribution(A, null, give(pantryA, "2026-11-19", "FOOD", "35", "700.00", 33, 80, null, null, false), "ann", TODAY);
        svc.saveDistribution(A, null, give(benevolenceA, "2026-12-02", "FINANCIAL", null, "250.00", 1, 3, "A-17", null, false), "ann", TODAY);   // other program: no clash
        svc.saveDistribution(B, null, give(pantryB, "2026-11-06", "FOOD", "10", "150.00", 9, 20, "A-17", null, false), "bob", TODAY);          // other church: no clash

        assertThatThrownBy(() -> svc.saveDistribution(A, null, give(pantryA, "2026-11-25", "FOOD", "1", "20", 1, 2, "a-17", null, false), "ann", TODAY))
                .isInstanceOf(RepeatException.class).hasMessageContaining("2026-11-05").hasMessageContaining("30-day");
        svc.saveDistribution(A, null, give(pantryA, "2026-12-06", "FOOD", "1", "20", 1, 2, "A-17", null, false), "ann", TODAY);                // 31 days later: fine
        Long confirmed = ((Number) svc.saveDistribution(A, null, give(pantryA, "2026-12-10", "FOOD", "1", "20", 1, 2, "A-17", null, true), "ann", TODAY).get("id")).longValue();
        // Editing that same record does not clash with itself.
        svc.saveDistribution(A, confirmed, give(pantryA, "2026-12-11", "FOOD", "2", "40", 1, 2, "A-17", null, true), "ann", TODAY);

        assertThatThrownBy(() -> svc.saveDistribution(A, null, give(pantryB, "2026-12-01", "FOOD", "1", "1", 1, 1, null, null, false), "ann", TODAY)).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.saveDistribution(A, null, give(pantryA, "2027-06-01", "FOOD", "1", "1", 1, 1, null, null, false), "ann", TODAY)).hasMessageContaining("future");
        assertThatThrownBy(() -> svc.saveDistribution(A, null, give(pantryA, "2026-12-01", "FOOD", "1", "-5", 1, 1, null, null, false), "ann", TODAY)).hasMessageContaining("negative");
        assertThatThrownBy(() -> svc.removeDistribution(B, confirmed)).hasMessageContaining("not found");

        assertThat(svc.distributions(A, LocalDate.of(2026, 1, 1), TODAY, null, TODAY)).hasSize(5);
        assertThat(svc.distributions(A, LocalDate.of(2026, 1, 1), TODAY, benevolenceA, TODAY)).hasSize(1);
        assertThat(svc.distributions(B, LocalDate.of(2026, 1, 1), TODAY, null, TODAY)).hasSize(1).first().satisfies(m -> assertThat(m.get("program")).isEqualTo("Food Pantry"));
        assertThatThrownBy(() -> svc.distributions(A, LocalDate.of(2010, 1, 1), TODAY, null, TODAY)).hasMessageContaining("five years");
    }

    @Test @Order(3)
    @DisplayName("impact report: totals by program, kind and month for one church and one period only")
    @SuppressWarnings("unchecked")
    void impact() {
        Map<String, Object> nov = svc.impact(A, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY);
        assertThat(totals(nov)).containsEntry("records", 2).containsEntry("households", 71).containsEntry("individuals", 176).containsEntry("volunteers", 8);
        assertThat((BigDecimal) totals(nov).get("value")).isEqualByComparingTo("1500.00");
        assertThat((BigDecimal) totals(nov).get("volunteerHours")).isEqualByComparingTo("13.00");
        Map<String, Object> year = svc.impact(A, null, null, TODAY);                                  // default: this year so far
        assertThat(year).containsEntry("from", "2026-01-01").containsEntry("to", "2026-12-13");
        assertThat(totals(year)).containsEntry("records", 5).containsEntry("households", 74);
        assertThat((BigDecimal) totals(year).get("value")).isEqualByComparingTo("1810.00");
        List<Map<String, Object>> byProgram = (List<Map<String, Object>>) year.get("byProgram");
        assertThat(byProgram).extracting(m -> m.get("program")).containsExactly("Benevolence", "Food Pantry");
        assertThat(byProgram.get(1)).containsEntry("households", 73);
        assertThat((List<Map<String, Object>>) year.get("byMonth")).extracting(m -> m.get("month")).containsExactly("2026-11", "2026-12");
        assertThat((List<Map<String, Object>>) year.get("byCategory")).extracting(m -> m.get("category")).containsExactly("FOOD", "FINANCIAL");
        assertThat(totals(svc.impact(B, null, null, TODAY))).containsEntry("records", 1).containsEntry("households", 9);
    }

    @Test @Order(4)
    @DisplayName("pantry stock: goods in and out add up; a distribution takes goods off the shelf and puts them back when removed")
    @SuppressWarnings("unchecked")
    void stock() {
        cansA = ((Number) svc.saveStockItem(A, null, "Canned vegetables", "cans", bd("50"), null).get("id")).longValue();
        assertThatThrownBy(() -> svc.saveStockItem(A, null, "canned vegetables", null, null, null)).hasMessageContaining("already an item");
        svc.addStockMove(A, cansA, LocalDate.of(2026, 12, 1), "IN", bd("200"), "Harvest drive", "ann", TODAY);
        Long out = ((Number) svc.addStockMove(A, cansA, LocalDate.of(2026, 12, 2), "OUT", bd("20"), "Expired", "ann", TODAY).get("id")).longValue();
        assertThatThrownBy(() -> svc.addStockMove(B, cansA, LocalDate.of(2026, 12, 2), "IN", bd("5"), null, "bob", TODAY)).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.addStockMove(A, cansA, LocalDate.of(2026, 12, 2), "SIDEWAYS", bd("5"), null, "ann", TODAY)).hasMessageContaining("came in or went out");

        Long given = ((Number) svc.saveDistribution(A, null, give(pantryA, "2026-12-12", "FOOD", "140", "210", 30, 70, null, cansA, false), "ann", TODAY).get("id")).longValue();
        List<Map<String, Object>> items = (List<Map<String, Object>>) svc.stock(A).get("items");
        assertThat((BigDecimal) items.get(0).get("onHand")).isEqualByComparingTo("40");
        assertThat(items.get(0)).containsEntry("low", true);                                          // 40 is at or under 50
        // Changing the quantity replaces the shelf entry instead of adding a second one.
        svc.saveDistribution(A, given, give(pantryA, "2026-12-12", "FOOD", "100", "150", 30, 70, null, cansA, false), "ann", TODAY);
        assertThat((BigDecimal) ((List<Map<String, Object>>) svc.stock(A).get("items")).get(0).get("onHand")).isEqualByComparingTo("80");
        Long fromDist = jdbc.queryForObject("select id from outreach_stock_move where app_client_id = ? and distribution_id = ?", Long.class, A, given);
        assertThatThrownBy(() -> svc.removeStockMove(A, fromDist)).hasMessageContaining("belongs to a distribution");
        assertThatThrownBy(() -> svc.saveDistribution(A, null, give(pantryA, "2026-12-12", "FOOD", null, "1", 1, 1, null, cansA, false), "ann", TODAY)).hasMessageContaining("how many");
        svc.removeDistribution(A, given);
        assertThat((BigDecimal) ((List<Map<String, Object>>) svc.stock(A).get("items")).get(0).get("onHand")).isEqualByComparingTo("180");
        svc.removeStockMove(A, out);
        assertThat((BigDecimal) ((List<Map<String, Object>>) svc.stock(A).get("items")).get(0).get("onHand")).isEqualByComparingTo("200");
        assertThat((List<?>) svc.stock(B).get("items")).isEmpty();
        assertThat(svc.removeStockItem(A, cansA)).containsEntry("deactivated", true);                 // it has history: switched off, kept
    }

    @Test @Order(5)
    @DisplayName("missions partners and support sent, and mission trips with their team's fundraising")
    @SuppressWarnings("unchecked")
    void missions() {
        Long lee = ((Number) svc.savePartner(A, null, "The Lee family", "MISSIONARY", "Kenya", bd("300"), LocalDate.of(2024, 1, 1), null, null, "ann").get("id")).longValue();
        Long shelter = ((Number) svc.savePartner(A, null, "City Shelter", "ORGANIZATION", "Kansas City", null, null, null, null, "ann").get("id")).longValue();
        svc.addSupport(A, lee, LocalDate.of(2026, 11, 1), bd("300"), null, "ann", TODAY);
        svc.addSupport(A, lee, LocalDate.of(2026, 12, 1), bd("300"), "December", "ann", TODAY);
        svc.addSupport(A, lee, LocalDate.of(2025, 12, 1), bd("250"), null, "ann", TODAY);
        assertThatThrownBy(() -> svc.addSupport(B, lee, LocalDate.of(2026, 12, 1), bd("1"), null, "bob", TODAY)).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.addSupport(A, lee, LocalDate.of(2026, 12, 1), bd("0"), null, "ann", TODAY)).hasMessageContaining("amount");
        Map<String, Object> p = svc.partners(A, TODAY).stream().filter(m -> m.get("id").equals(lee)).findFirst().orElseThrow();
        assertThat((BigDecimal) p.get("sentThisYear")).isEqualByComparingTo("600");
        assertThat((BigDecimal) p.get("sentTotal")).isEqualByComparingTo("850");
        assertThat(p).containsEntry("lastSent", "2026-12-01");
        assertThat((BigDecimal) svc.impact(A, null, null, TODAY).get("missionsSent")).isEqualByComparingTo("600");
        assertThat(svc.partners(B, TODAY)).isEmpty();
        assertThat(svc.supportPayments(B, null)).isEmpty();
        assertThat(svc.removePartner(A, shelter)).containsEntry("removed", true);                     // nothing sent: deleted
        assertThat(svc.removePartner(A, lee)).containsEntry("deactivated", true);                     // has payments: kept

        Long trip = ((Number) svc.saveTrip(A, null, "Guatemala 2027", "Antigua", LocalDate.of(2027, 6, 1), LocalDate.of(2027, 6, 10), null, null, "ann").get("id")).longValue();
        assertThatThrownBy(() -> svc.saveTrip(A, null, "Backwards", null, LocalDate.of(2027, 6, 10), LocalDate.of(2027, 6, 1), null, null, "ann")).hasMessageContaining("ends before");
        Long sam = ((Number) svc.saveParticipant(A, trip, null, "Sam Carter", bd("2000"), bd("500")).get("id")).longValue();
        svc.saveParticipant(A, trip, null, "Dana Wu", bd("2000"), bd("1500"));
        assertThatThrownBy(() -> svc.saveParticipant(B, trip, null, "Intruder", null, null)).hasMessageContaining("not found");
        Map<String, Object> t = svc.trips(A).get(0);
        assertThat((BigDecimal) t.get("goal")).isEqualByComparingTo("4000");                           // no trip goal: the team's goals added up
        assertThat((BigDecimal) t.get("raised")).isEqualByComparingTo("2000");
        assertThat(t).containsEntry("percent", 50);
        assertThat((List<?>) t.get("team")).hasSize(2);
        svc.removeParticipant(A, trip, sam);
        assertThat((List<?>) svc.trips(A).get(0).get("team")).hasSize(1);
        assertThat(svc.trips(B)).isEmpty();
        assertThatThrownBy(() -> svc.removeTrip(B, trip)).hasMessageContaining("not found");
        svc.removeTrip(A, trip);
        assertThat(jdbc.queryForObject("select count(*) from mission_trip_participant where app_client_id = ?", Integer.class, A)).isZero();
    }

    @Test @Order(6)
    @DisplayName("a program with records is switched off and kept; an empty one is deleted")
    void removePrograms() {
        assertThat(svc.removeProgram(A, pantryA)).containsEntry("deactivated", true);
        assertThat(svc.programs(A).stream().filter(m -> m.get("id").equals(pantryA)).findFirst().orElseThrow()).containsEntry("active", false);
        Long empty = ((Number) svc.saveProgram(A, null, "Clothing Closet", "CLOTHING", null, null, null, null, "ann").get("id")).longValue();
        assertThat(svc.removeProgram(A, empty)).containsEntry("removed", true);
        assertThatThrownBy(() -> svc.removeProgram(B, benevolenceA)).hasMessageContaining("not found");
        // Past reports still include the switched-off program.
        assertThat(totals(svc.impact(A, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), TODAY))).containsEntry("households", 71);
    }

    private static MockHttpServletRequest staff(String church, String username, String role) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", church); s.setAttribute("clientId", church); s.setAttribute("username", username); s.setAttribute("role", role);
        s.setAttribute("privilegesRefreshedAt", System.currentTimeMillis());
        req.setSession(s);
        return req;
    }

    @Test @Order(7)
    @DisplayName("Genius Assistant: figures for the asker's own church and period")
    void assistant() {
        Map<String, Object> a = ai.handle(staff(A, "ann", "Admin"), "How many households did the food pantry serve in November?", false, TODAY);
        assertThat(String.valueOf(a.get("answer"))).contains("From Nov 1, 2026 to Nov 30, 2026", "Food Pantry", "2 distributions", "71 households", "$1,500.00");
        Map<String, Object> b = ai.handle(staff(B, "bob", "Admin"), "How many households did the food pantry serve in November?", false, TODAY);
        assertThat(String.valueOf(b.get("answer"))).contains("9 households", "$150.00").doesNotContain("71");
        assertThat(String.valueOf(ai.handle(staff(A, "ann", "Admin"), "How much did we send to missions this year?", false, TODAY).get("answer")))
                .contains("$600.00", "The Lee family");
        assertThat(String.valueOf(ai.handle(staff(A, "ann", "Admin"), "What is running low in the pantry?", false, TODAY).get("answer"))).contains("No pantry items");   // switched off
        assertThat(ai.handle(staff(A, "ann", "User"), "How many households did the food pantry serve in November?", false, TODAY)).containsEntry("noAccess", true);
    }

    @Test @Order(8)
    @DisplayName("hidden menu items: kept per login and per church, shown again one at a time or all at once")
    void hiddenMenuItems() {
        MockHttpServletRequest ann = staff(A, "ann", "Admin"), amy = staff(A, "amy", "User"), annB = staff(B, "ann", "Admin");
        nav.save(ann, Map.of("itemId", "accounting"));
        nav.save(ann, Map.of("itemId", "general/events"));
        nav.save(ann, Map.of("itemId", "accounting"));                                                // twice: still one row
        nav.save(amy, Map.of("itemId", "more/ticketing"));
        assertThat(nav.list(ann).getBody().toString()).contains("hidden=[accounting, general/events]");
        assertThat(nav.list(amy).getBody().toString()).contains("hidden=[more/ticketing]");
        assertThat(nav.list(annB).getBody().toString()).contains("hidden=[]");                         // same username, other church
        nav.save(ann, Map.of("itemId", "accounting", "hidden", false));
        assertThat(nav.list(ann).getBody().toString()).contains("hidden=[general/events]");
        nav.save(ann, Map.of("showAll", true));
        assertThat(nav.list(ann).getBody().toString()).contains("hidden=[]");
        assertThat(nav.list(amy).getBody().toString()).contains("hidden=[more/ticketing]");            // someone else's list is untouched
        assertThat(jdbc.queryForObject("select count(*) from user_nav_hidden where client_id = ?", Integer.class, A)).isEqualTo(1);
        // The whole list at once (what the menu sends): replaces Ann's list only, and sending it twice leaves one row each.
        nav.save(ann, Map.of("set", List.of("admin", "general/events")));
        nav.save(ann, Map.of("set", List.of("admin", "general/events")));
        assertThat(nav.list(ann).getBody().toString()).contains("hidden=[admin, general/events]");
        nav.save(ann, Map.of("set", List.of("general/events", "more")));
        assertThat(jdbc.queryForList("select item_id from user_nav_hidden where client_id = ? and user_ref = 'user:ann' order by item_id", String.class, A))
                .containsExactly("general/events", "more");
        assertThat(nav.list(amy).getBody().toString()).contains("hidden=[more/ticketing]");            // same church, another login: untouched
        assertThat(nav.list(annB).getBody().toString()).contains("hidden=[]");                         // same username in another church: untouched
        nav.save(ann, Map.of("set", List.of()));
        assertThat(jdbc.queryForObject("select count(*) from user_nav_hidden where client_id = ?", Integer.class, A)).isEqualTo(1);
    }
}
