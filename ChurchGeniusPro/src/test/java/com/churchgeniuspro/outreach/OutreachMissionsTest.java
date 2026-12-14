package com.churchgeniuspro.outreach;

import com.churchgeniuspro.controller.NavHiddenController;
import com.churchgeniuspro.controller.OutreachController;
import com.churchgeniuspro.hibernate.UserNavHidden;
import com.churchgeniuspro.outreach.OutreachService.OutreachException;
import com.churchgeniuspro.repository.UserNavHiddenRepository;
import com.churchgeniuspro.util.PermissionCatalog;
import com.churchgeniuspro.util.RolePermissionDefaults;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Outreach &amp; Missions and the personal hide / show of menu items (2026-12-13): access, rules
 * and wiring. The queries run on PostgreSQL in OutreachMissionsIT.
 */
@DisplayName("Outreach & Missions, and hiding menu items")
class OutreachMissionsTest {

    static String read(String p) throws IOException { return Files.readString(Paths.get(p)); }

    private static MockHttpServletRequest session(String role, String privileges, Map<String, Object> extra) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        s.setAttribute("privilegesRefreshedAt", System.currentTimeMillis());   // "just refreshed", so PermissionRefresher leaves the map alone
        if (privileges != null) s.setAttribute("privileges", privileges);
        extra.forEach(s::setAttribute);
        req.setSession(s);
        return req;
    }

    // ---------------------------------------------------------------- access

    @Test
    @DisplayName("Admin and SuperAdmin: on unless unticked; other staff roles: only when ticked; church always; members never")
    void accessRule() {
        assertThat(OutreachAccess.allowed(true, null, null)).isTrue();
        for (String r : List.of("Admin", "SuperAdmin")) {
            assertThat(OutreachAccess.allowed(false, r, null)).isTrue();
            assertThat(OutreachAccess.allowed(false, r, "{\"general.reminders\":true}")).isTrue();
            assertThat(OutreachAccess.allowed(false, r, "{\"general.outreach\":false}")).isFalse();
            assertThat(OutreachAccess.allowed(false, r, "{\"general\":false,\"general.outreach\":true}")).isFalse();
        }
        for (String r : List.of("User", "Accountant", "Limited")) {
            assertThat(OutreachAccess.allowed(false, r, null)).isFalse();
            assertThat(OutreachAccess.allowed(false, r, "{\"general.textinbox\":true}")).isFalse();
            assertThat(OutreachAccess.allowed(false, r, "{\"general.outreach\":true}")).isTrue();
            assertThat(OutreachAccess.allowed(false, r, "not json")).isFalse();
        }
        assertThat(OutreachAccess.allowed(false, "Member", "{\"general.outreach\":true}")).isFalse();

        assertThat(OutreachAccess.clientId(session("Admin", null, Map.of()))).isEqualTo("C1");
        assertThat(OutreachAccess.clientId(session("User", null, Map.of()))).isNull();
        assertThat(OutreachAccess.clientId(session("Admin", null, Map.of("memberId", 7)))).isNull();
        assertThat(OutreachAccess.clientId(session("Admin", null, Map.of("tempAccessId", 1L)))).isNull();
        assertThat(OutreachAccess.clientId(session("Admin", null, Map.of("ntagCredId", 1L)))).isNull();
        assertThat(OutreachAccess.clientId(new MockHttpServletRequest())).isNull();
    }

    @Test
    @DisplayName("every endpoint refuses a login without access and never reaches the service")
    void controllerRefuses() {
        OutreachService svc = mock(OutreachService.class);
        OutreachController c = new OutreachController(svc);
        MockHttpServletRequest user = session("User", null, Map.of());
        List<ResponseEntity<?>> answers = List.of(c.options(user), c.programs(user), c.saveProgram(Map.of("name", "x"), user), c.removeProgram(1L, user),
                c.distributions(null, null, null, user), c.saveDistribution(Map.of(), user), c.removeDistribution(1L, user), c.impact(null, null, user),
                c.partners(user), c.savePartner(Map.of(), user), c.removePartner(1L, user), c.support(null, user), c.addSupport(Map.of(), user), c.removeSupport(1L, user),
                c.trips(user), c.saveTrip(Map.of(), user), c.removeTrip(1L, user), c.saveParticipant(1L, Map.of(), user), c.removeParticipant(1L, 1L, user),
                c.stock(user), c.saveStockItem(Map.of(), user), c.removeStockItem(1L, user), c.addStockMove(Map.of(), user), c.removeStockMove(1L, user));
        assertThat(answers).allSatisfy(a -> assertThat(a.getStatusCode().value()).isEqualTo(403));
        verifyNoInteractions(svc);
        assertThat(c.page(user)).doesNotContain("outreach.html");
        assertThat(c.page(session("Admin", null, Map.of()))).isEqualTo("forward:/outreach.html");
        assertThat(c.page(new MockHttpServletRequest())).contains("redirect:");
    }

    @Test
    @DisplayName("the church is always the session's: a clientId in the request body or query is ignored")
    void churchFromSession() {
        OutreachService svc = mock(OutreachService.class);
        when(svc.programs("C1")).thenReturn(List.of());
        MockHttpServletRequest admin = session("Admin", null, Map.of());
        admin.setParameter("clientId", "OTHER"); admin.setParameter("appClientId", "OTHER");
        new OutreachController(svc).programs(admin);
        verify(svc).programs("C1");
        verify(svc, never()).programs("OTHER");
    }

    @Test
    @DisplayName("bad input is a 400 with the reason; a repeat inside the waiting period is a 409 the page can confirm")
    void controllerMessages() {
        OutreachService svc = mock(OutreachService.class);
        OutreachController c = new OutreachController(svc);
        MockHttpServletRequest admin = session("Admin", null, Map.of());
        assertThat(c.saveDistribution(Map.of("programId", 1, "date", "not-a-date"), admin).getStatusCode().value()).isEqualTo(400);
        assertThat(c.saveDistribution(Map.of("programId", 1, "date", "2026-12-01", "households", "2.5"), admin).getBody().toString()).contains("whole number");
        assertThat(c.addSupport(Map.of("partnerId", 1, "date", "2026-12-01", "amount", "abc"), admin).getBody().toString()).contains("not a number");
        when(svc.saveDistribution(anyString(), any(), any(), any(), any()))
                .thenThrow(new OutreachService.RepeatException("Reference A-17 was already helped", LocalDate.of(2026, 12, 1)));
        ResponseEntity<?> r = c.saveDistribution(Map.of("programId", 1, "date", "2026-12-10", "category", "FOOD", "reference", "A-17"), admin);
        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(r.getBody().toString()).contains("repeat=true", "lastOn=2026-12-01");
    }

    @Test
    @DisplayName("over HTTP: the page's JSON (numbers typed as text, empty fields) reaches the service as dates, amounts and counts")
    void overHttp() throws Exception {
        OutreachService svc = mock(OutreachService.class);
        when(svc.saveDistribution(anyString(), any(), any(), any(), any())).thenReturn(Map.of("id", 9L));
        when(svc.removeProgram("C1", 4L)).thenReturn(Map.of("removed", true, "deactivated", false));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new OutreachController(svc)).build();
        MockHttpSession admin = (MockHttpSession) session("Admin", null, Map.of()).getSession();
        String json = "{\"id\":null,\"programId\":\"3\",\"date\":\"2026-12-01\",\"category\":\"FOOD\",\"item\":\"Grocery boxes\",\"quantity\":\"40\",\"unit\":\"boxes\","
                + "\"value\":\"1,250.50\",\"households\":\"38\",\"individuals\":\"\",\"volunteers\":5,\"volunteerHours\":\"12.5\",\"reference\":\"A-17\",\"stockItemId\":\"\",\"confirmRepeat\":false}";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/outreach/distributions").session(admin)
                        .contentType("application/json").content(json))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id").value(9));
        var in = org.mockito.ArgumentCaptor.forClass(OutreachService.DistributionInput.class);
        verify(svc).saveDistribution(org.mockito.ArgumentMatchers.eq("C1"), org.mockito.ArgumentMatchers.isNull(), in.capture(), org.mockito.ArgumentMatchers.eq("ann"), any());
        assertThat(in.getValue().programId()).isEqualTo(3L);
        assertThat(in.getValue().date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(in.getValue().value()).isEqualByComparingTo("1250.50");
        assertThat(in.getValue().households()).isEqualTo(38);
        assertThat(in.getValue().individuals()).isNull();
        assertThat(in.getValue().volunteers()).isEqualTo(5);
        assertThat(in.getValue().stockItemId()).isNull();
        assertThat(in.getValue().confirmRepeat()).isFalse();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/outreach/programs/4").session(admin))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.removed").value(true));
        // No session: the API refuses and the page sends the visitor to sign in.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/outreach/impact"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/outreach"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is3xxRedirection());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/outreach").session(admin))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl("/outreach.html"));
    }

    // ---------------------------------------------------------------- rules

    @Test
    @DisplayName("text is trimmed and length-limited; money and counts refuse negatives")
    void inputRules() {
        assertThat(OutreachService.clean("  Grocery boxes \u0007 ", 200, "x")).isEqualTo("Grocery boxes");
        assertThat(OutreachService.clean("   ", 200, "x")).isNull();
        assertThatThrownBy(() -> OutreachService.clean("x".repeat(61), 60, "The reference label")).isInstanceOf(OutreachException.class).hasMessageContaining("60");
        assertThatThrownBy(() -> OutreachService.required(" ", 150, "A program name")).hasMessage("Enter a program name.");
        assertThat(OutreachService.money(new BigDecimal("12.345"), "x")).isEqualByComparingTo("12.35");
        assertThatThrownBy(() -> OutreachService.money(new BigDecimal("-1"), "The value")).hasMessage("The value cannot be negative.");
        assertThatThrownBy(() -> OutreachService.count(-3, "Households served")).hasMessageContaining("negative");
        assertThat(OutreachService.count(null, "x")).isNull();
        assertThat(OutreachService.PROGRAM_TYPES).containsKeys("FOOD_PANTRY", "BENEVOLENCE", "HOUSING", "PRISON", "RECOVERY");
        assertThat(OutreachService.PROGRAM_TYPES.values()).contains("Food Pantry", "Prison Ministry", "Recovery Ministry", "Housing Help");
    }

    // ---------------------------------------------------------------- no personal details of people helped

    /** Columns that would hold a personal detail of a person helped. */
    static final Pattern PERSONAL = Pattern.compile("(?i)\\b\\w*(recipient|beneficiar|client_name|first_name|last_name|full_name|phone|email|address|dob|birth|ssn|social_security|"
            + "diagnos|health|medical|addiction|sobriety|substance|treatment|criminal|offen[cs]e|inmate|incarcerat|conviction|income|immigration|citizenship|gender|ethnic|race|"
            + "photo|case_note|notes)\\w*\\b");

    @Test
    @DisplayName("no outreach table has a column for a recipient or any personal detail, and distributions have no free-text note")
    void noPersonalColumns() throws IOException {
        String sql = read("scripts/sql/migrate_production.sql");
        String section = sql.substring(sql.indexOf("-- 2026-12-13  Outreach & Missions"), sql.indexOf("-- 2026-12-13  Side menu"));
        List<String> columns = new ArrayList<>();
        Matcher m = Pattern.compile("(?m)^\\s{4}([a-z_]+)\\s+(?:BIGSERIAL|BIGINT|VARCHAR|NUMERIC|INTEGER|DATE|TIMESTAMP|BOOLEAN)").matcher(section);
        while (m.find()) columns.add(m.group(1));
        assertThat(columns).hasSizeGreaterThan(60);
        for (String col : columns) assertThat(PERSONAL.matcher(col).find()).as("column " + col).isFalse();
        // The one name column on a person is the church's own mission-trip team member, and partners are organizations or missionaries.
        assertThat(columns).contains("reference_label", "households", "individuals");
        String dist = section.substring(section.indexOf("outreach_distribution ("), section.indexOf("CREATE INDEX IF NOT EXISTS idx_outreach_distribution_client_date"));
        assertThat(dist).doesNotContain(" note ").doesNotContain("description");
        for (String entity : List.of("OutreachProgram", "OutreachDistribution", "OutreachStockItem", "OutreachStockMove")) {
            String java = read("src/main/java/com/churchgeniuspro/hibernate/" + entity + ".java");
            Matcher f = Pattern.compile("private \\w+ (\\w+);").matcher(java);
            while (f.find()) assertThat(PERSONAL.matcher(f.group(1).replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT)).find()).as(entity + "." + f.group(1)).isFalse();
        }
    }

    @Test
    @DisplayName("the migration section only creates new tables and indexes")
    void migrationOnlyAdds() throws IOException {
        String sql = read("scripts/sql/migrate_production.sql");
        String section = sql.substring(sql.indexOf("-- 2026-12-13  Outreach & Missions"));
        String code = section.replaceAll("(?m)--.*$", "");
        assertThat(code).doesNotContainIgnoringCase("ALTER TABLE").doesNotContainIgnoringCase("DROP ").doesNotContainIgnoringCase("UPDATE ")
                .doesNotContainIgnoringCase("DELETE ").doesNotContainIgnoringCase("INSERT ");
        Matcher m = Pattern.compile("(?m)^CREATE\\s+(\\w+)").matcher(code);
        int n = 0;
        while (m.find()) { n++; assertThat(code.substring(m.start(), m.start() + 40)).containsPattern("CREATE (TABLE|INDEX) IF NOT EXISTS"); }
        assertThat(n).isEqualTo(19);   // 9 tables + 10 indexes
        for (String t : List.of("outreach_program", "outreach_distribution", "missions_partner", "missions_support", "mission_trip",
                "mission_trip_participant", "outreach_stock_item", "outreach_stock_move", "user_nav_hidden"))
            assertThat(code).contains("CREATE TABLE IF NOT EXISTS " + t + " (");
    }

    // ---------------------------------------------------------------- wiring

    @Test
    @DisplayName("permission key, Admin default, menu link, session flag, assistant entry and help article are all in place")
    void wiring() throws IOException {
        assertThat(PermissionCatalog.keys()).contains(OutreachAccess.KEY);
        assertThat(RolePermissionDefaults.ADMIN_DEFAULT_KEYS).contains("general.outreach", "general.textinbox");
        assertThat(RolePermissionDefaults.map("Admin")).containsEntry("general.outreach", true);
        assertThat(RolePermissionDefaults.map("SuperAdmin")).containsEntry("general.outreach", true);
        for (String r : List.of("User", "Accountant", "Limited")) assertThat(RolePermissionDefaults.map(r)).containsEntry("general.outreach", false).containsEntry("general.reminders", true);
        String users = read("src/main/resources/static/viewUsers.html");
        assertThat(users).contains("{ key: 'general.outreach',      label: 'Outreach & Missions', standalone: true }")
                .contains("const ADMIN_DEFAULT_KEYS = ['general.textinbox', 'general.outreach'];");
        String shell = read("src/main/resources/static/shell.js");
        assertThat(shell).contains("{ id: 'general/outreach',     label: 'Outreach & Missions', icon: '&#x1F91D;', href: '/outreach' }");
        // The sections are untouched: the same eight, in the same order.
        Matcher sec = Pattern.compile("(?m)^    \\{ id: '([a-z]+)', label: '").matcher(shell);
        List<String> sections = new ArrayList<>();
        while (sec.find()) sections.add(sec.group(1));
        assertThat(sections).containsExactly("members", "admin", "accounting", "general", "activity", "more", "pastor", "reminders");
        assertThat(read("src/main/java/com/churchgeniuspro/controller/SessionController.java"))
                .contains("navAccess.put(\"/outreach\", outreach);").contains("OutreachAccess.clientId(request) != null");
        assertThat(read("src/main/resources/static/ai-assistant.js")).contains("target:'/outreach'").contains("perm:'general.outreach'");
        assertThat(new com.churchgeniuspro.service.HelpContentCatalog().byId("outreach_missions")).isNotNull();
        String page = read("src/main/resources/static/outreach.html");
        assertThat(page).contains("<script src=\"/cgp-api.js\"></script>").contains("button{cursor:pointer;font-family:inherit;border:none;background:none;}")
                .contains("activePage: 'general/outreach'").contains("never the names or personal details")
                .contains("Please do not type names, addresses, health or other personal details")
                .doesNotContain("alert(").doesNotContain("confirm(");
        assertThat(read("src/main/java/com/churchgeniuspro/controller/AiDataSearchController.java")).contains("outreach.handle(request, question");
    }

    @Test
    @DisplayName("Permissions screen: ticked by default for Admin and SuperAdmin, offered but unticked for other staff — also for logins saved before the box existed")
    void permissionScreenDefaults() throws IOException {
        // Never-saved logins: the role defaults.
        assertThat(RolePermissionDefaults.map("Admin")).containsEntry("general.outreach", true);
        assertThat(RolePermissionDefaults.map("SuperAdmin")).containsEntry("general.outreach", true);
        for (String r : List.of("User", "Accountant", "Limited")) assertThat(RolePermissionDefaults.map(r)).containsEntry("general.outreach", false);
        // Logins saved before the box existed: the server rule the screen now mirrors.
        String oldMap = "{\"general\":true,\"general.reminders\":true}";
        assertThat(OutreachAccess.allowed(false, "Admin", oldMap)).isTrue();
        assertThat(OutreachAccess.allowed(false, "SuperAdmin", oldMap)).isTrue();
        assertThat(OutreachAccess.allowed(false, "User", oldMap)).isFalse();
        assertThat(OutreachAccess.allowed(false, "Admin", "{\"general\":false}")).isFalse();
        String users = read("src/main/resources/static/viewUsers.html");
        assertThat(users).contains("fillAdminDefaultKeys(_permMap, role, _permIsMember);")
                .contains("if (Object.prototype.hasOwnProperty.call(map, key)) return;      // a saved choice is kept as it is")
                .contains("map[key] = adminRole && map[key.split('.')[0]] !== false;");
        // It runs when the editor opens, before the tree is drawn.
        assertThat(users.indexOf("fillAdminDefaultKeys(_permMap, role, _permIsMember);")).isLessThan(users.indexOf("renderPermTree();\n    document.getElementById('permModal').classList.add('open');"));
    }

    // ---------------------------------------------------------------- Genius Assistant

    @Test
    @DisplayName("the assistant takes outreach figure questions and leaves everything else alone")
    void assistantRecognises() {
        for (String q : List.of("How many households did the food pantry serve in November?", "How much did we send to missions this year?",
                "Total benevolence given last month", "What is running low in the pantry?", "Record a food pantry distribution",
                "outreach summary for 2026", "how much has the mission trip raised"))
            assertThat(AiOutreachAnswerService.isOutreachQuestion(q)).as(q).isTrue();
        for (String q : List.of("How do I record a distribution?", "What is Outreach & Missions?", "Add an income of $50 for missions", "How many members do we have?",
                "Create a meeting for the outreach team", "Send an email to the missions committee", "add an expense for the food pantry", ""))
            assertThat(AiOutreachAnswerService.isOutreachQuestion(q)).as(q).isFalse();
        assertThat(AiOutreachAnswerService.isOutreachQuestion(null)).isFalse();
    }

    @Test
    @DisplayName("the period in a question: a month, last month, this year, a year; the default is this year so far")
    void assistantPeriod() {
        LocalDate today = LocalDate.of(2026, 12, 13);
        assertThat(AiOutreachAnswerService.period("served in November", today)).containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(AiOutreachAnswerService.period("served in Feb 2025", today)).containsExactly(LocalDate.of(2025, 2, 1), LocalDate.of(2025, 2, 28));
        assertThat(AiOutreachAnswerService.period("served last month", today)).containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(AiOutreachAnswerService.period("this month", today)).containsExactly(LocalDate.of(2026, 12, 1), today);
        assertThat(AiOutreachAnswerService.period("last year", today)).containsExactly(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31));
        assertThat(AiOutreachAnswerService.period("in 2025", today)).containsExactly(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31));
        assertThat(AiOutreachAnswerService.period("how many households", today)).containsExactly(LocalDate.of(2026, 1, 1), today);
        // "may" as a verb is not the month; January asked in December is this year's, a later month is last year's
        assertThat(AiOutreachAnswerService.period("how many households may we have served", today)).containsExactly(LocalDate.of(2026, 1, 1), today);
        assertThat(AiOutreachAnswerService.period("served in May", today)).containsExactly(LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31));
        assertThat(AiOutreachAnswerService.period("in March", LocalDate.of(2026, 2, 10))).containsExactly(LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 31));
    }

    @Test
    @DisplayName("a login without the permission gets no figures; an open conversation is not interrupted")
    void assistantAccess() {
        OutreachService svc = mock(OutreachService.class);
        AiOutreachAnswerService ai = new AiOutreachAnswerService(svc);
        LocalDate today = LocalDate.of(2026, 12, 13);
        Map<String, Object> denied = ai.handle(session("User", null, Map.of()), "How many households did the food pantry serve?", false, today);
        assertThat(denied).containsEntry("noAccess", true).doesNotContainKey("link");
        assertThat(String.valueOf(denied.get("answer"))).contains("not switched on for your login");
        verifyNoInteractions(svc);
        assertThat(ai.handle(session("Admin", null, Map.of()), "How many households did the food pantry serve?", true, today)).isNull();
        assertThat(ai.handle(session("Admin", null, Map.of()), "How many members do we have?", false, today)).isNull();
        Map<String, Object> link = ai.handle(session("Admin", null, Map.of()), "Record a food pantry distribution", false, today);
        assertThat(link).containsEntry("intent", "outreach.link").containsEntry("readOnly", true);
        assertThat(link.get("link").toString()).contains("/outreach");
        verifyNoInteractions(svc);
    }

    // ---------------------------------------------------------------- hiding menu items

    @Test
    @DisplayName("hide / show is for Staff Portal logins only, per login, and accepts only menu ids")
    void navHidden() {
        UserNavHiddenRepository repo = mock(UserNavHiddenRepository.class);
        List<UserNavHidden> rows = new ArrayList<>();
        when(repo.findByClientIdAndUserRefOrderByIdAsc("C1", "user:ann")).thenAnswer(i -> new ArrayList<>(rows));
        when(repo.save(any())).thenAnswer(i -> { rows.add(i.getArgument(0)); return i.getArgument(0); });
        NavHiddenController c = new NavHiddenController(repo);

        MockHttpServletRequest staff = session("User", null, Map.of());
        assertThat(c.list(staff).getBody().toString()).contains("enabled=true", "hidden=[]");
        assertThat(c.save(staff, Map.of("itemId", "accounting")).getBody().toString()).contains("hidden=[accounting]");
        assertThat(c.save(staff, Map.of("itemId", "general/events", "hidden", true)).getBody().toString()).contains("accounting, general/events");
        c.save(staff, Map.of("itemId", "accounting"));                                   // hiding twice keeps one row
        assertThat(rows).hasSize(2).allSatisfy(r -> { assertThat(r.getClientId()).isEqualTo("C1"); assertThat(r.getUserRef()).isEqualTo("user:ann"); });
        for (String bad : List.of("", "../etc", "<script>", "Accounting", "a/b/c", "x".repeat(120), "general/ events"))
            assertThat(c.save(staff, Map.of("itemId", bad)).getStatusCode().value()).as(bad).isEqualTo(400);
        assertThat(rows).hasSize(2);

        // Not for the Member Portal, Kids Portal, temporary or NTAG sessions — and nothing is saved for them.
        for (Map<String, Object> extra : List.<Map<String, Object>>of(Map.of("memberId", 7), Map.of("tempAccessId", 1L), Map.of("ntagCredId", 1L))) {
            MockHttpServletRequest other = session("Admin", null, extra);
            assertThat(c.list(other).getBody().toString()).contains("enabled=false");
            assertThat(c.save(other, Map.of("itemId", "accounting")).getStatusCode().value()).isEqualTo(403);
        }
        assertThat(c.list(session("Member", null, Map.of())).getBody().toString()).contains("enabled=false");
        assertThat(c.list(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(401);
        assertThat(rows).hasSize(2);

        // The church login has its own list, keyed by the church.
        assertThat(NavHiddenController.staffRef(session(null, null, Map.of("church", true)))).isEqualTo("church:C1");
        for (String r : List.of("SuperAdmin", "Admin", "Accountant", "User", "Limited")) assertThat(NavHiddenController.staffRef(session(r, null, Map.of()))).isEqualTo("user:ann");
    }

    @Test
    @DisplayName("the whole list can be sent at once: it replaces that login's list and nobody else's, and repeating it changes nothing")
    void navHiddenSet() {
        UserNavHiddenRepository repo = mock(UserNavHiddenRepository.class);
        java.util.Map<String, List<UserNavHidden>> store = new java.util.HashMap<>();
        when(repo.findByClientIdAndUserRefOrderByIdAsc(anyString(), anyString())).thenAnswer(i -> new ArrayList<>(store.getOrDefault(i.getArgument(0) + "|" + i.getArgument(1), List.of())));
        when(repo.save(any())).thenAnswer(i -> { UserNavHidden h = i.getArgument(0); store.computeIfAbsent(h.getClientId() + "|" + h.getUserRef(), k -> new ArrayList<>()).add(h); return h; });
        org.mockito.Mockito.doAnswer(i -> { UserNavHidden h = i.getArgument(0); store.get(h.getClientId() + "|" + h.getUserRef()).remove(h); return null; }).when(repo).delete(any());
        NavHiddenController c = new NavHiddenController(repo);
        MockHttpServletRequest ann = session("Admin", null, Map.of());
        MockHttpServletRequest amy = session("Admin", null, Map.of("username", "amy"));     // same church, same role, another login

        assertThat(c.save(ann, Map.of("set", List.of("admin", "general/events"))).getBody().toString()).contains("hidden=[admin, general/events]");
        assertThat(c.save(ann, Map.of("set", List.of("admin", "general/events"))).getBody().toString()).contains("hidden=[admin, general/events]");   // again: no duplicates
        assertThat(store.get("C1|user:ann")).hasSize(2);
        assertThat(c.list(amy).getBody().toString()).contains("hidden=[]");                  // Amy's menu is untouched
        c.save(amy, Map.of("set", List.of("more")));
        assertThat(c.save(ann, Map.of("set", List.of("general/events", "accounting", "accounting"))).getBody().toString()).contains("hidden=[general/events, accounting]");
        assertThat(c.save(ann, Map.of("set", List.of())).getBody().toString()).contains("hidden=[]");                                                  // show all
        assertThat(store.get("C1|user:amy")).extracting(UserNavHidden::getItemId).containsExactly("more");
        // One bad id refuses the whole request and changes nothing.
        c.save(ann, Map.of("set", List.of("admin")));
        assertThat(c.save(ann, Map.of("set", List.of("general", "<script>"))).getStatusCode().value()).isEqualTo(400);
        assertThat(store.get("C1|user:ann")).extracting(UserNavHidden::getItemId).containsExactly("admin");
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 201; i++) tooMany.add("general/x" + i);
        assertThat(c.save(ann, Map.of("set", tooMany)).getStatusCode().value()).isEqualTo(400);
        assertThat(c.save(session("Admin", null, Map.of("memberId", 7)), Map.of("set", List.of("admin"))).getStatusCode().value()).isEqualTo(403);
    }

    @Test
    @DisplayName("hiding is display only: no page route, permission check or API reads it, and the menu code only ever adds a hiding class")
    void navHiddenIsNotAPermission() throws IOException {
        try (var files = Files.walk(Paths.get("src/main/java"))) {
            List<String> users = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try { return Files.readString(p).contains("UserNavHidden"); } catch (IOException e) { return false; }
            }).map(p -> p.getFileName().toString()).sorted().toList();
            assertThat(users).containsExactly("NavHiddenController.java", "UserNavHidden.java", "UserNavHiddenRepository.java");
        }
        String shell = read("src/main/resources/static/shell.js");
        String code = shell.substring(shell.indexOf("/* ── Hide / show menu sections and items"), shell.indexOf("// ── Generic favorites API"));
        // Items are hidden with a class; the only inline display this code sets is on its own row.
        assertThat(code).contains("sec.el.classList.toggle('cgp-nav-hid', secHidden);").contains("it.el.classList.toggle('cgp-nav-hid', itHidden);");
        Matcher m = Pattern.compile("(\\w[\\w.#'()]*)\\.style\\.display\\s*=").matcher(code);
        List<String> targets = new ArrayList<>();
        while (m.find()) targets.add(m.group(1));
        assertThat(targets).containsExactly("row");
        assertThat(code).doesNotContain("removeAttribute('style')").doesNotContain(".hidden = false");
        // Hidden means gone: nothing is drawn greyed-out-but-clickable any more.
        assertThat(code).doesNotContain("classList.toggle('cgp-nav-dim'").doesNotContain("classList.add('cgp-nav-dim'");
        String css = read("src/main/resources/static/shell.css");
        assertThat(css).contains(".cgp-nav-hid { display: none !important; }");
        // Nothing in the stylesheet can force a hidden-by-permission item back on screen.
        assertThat(css.substring(css.indexOf("/* ── Hide / show menu sections"), css.indexOf("/* ── Main area ── */")))
                .doesNotContainPattern("display:\\s*(block|flex)\\s*!important");
        // session.js, which applies roles, permissions and the plan to the menu, does not know about it.
        assertThat(read("src/main/resources/static/session.js")).doesNotContain("cgp-nav-hid").doesNotContain("nav-hidden");
    }
}
