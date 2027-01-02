package com.churchgeniuspro.worship;

import com.churchgeniuspro.controller.WorshipPlanningController;
import com.churchgeniuspro.hibernate.*;
import com.churchgeniuspro.util.AppClock;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 2027-01-02 — Extend Schedule adds dates after an automatic schedule and never changes an existing one. */
@DisplayName("Worship — Extend Schedule")
class ExtendScheduleTest {

    private static final String OURS = "CHURCH-A", THEIRS = "CHURCH-B";
    private static final long DRUMS = 10, VOCALS = 11, GUITAR = 12;

    InMemoryWorshipRepos db;
    WorshipPlanningController controller;
    MockedStatic<AppClock> clock;

    @BeforeEach
    void setUp() {
        clock = Mockito.mockStatic(AppClock.class);
        today("2027-01-02");
        db = new InMemoryWorshipRepos();
        db.group(1L, OURS, "English Worship");
        db.group(2L, THEIRS, "Other Church");
        List<WorshipInstrument> mine = List.of(db.instrument(DRUMS, 1L, "Drums"),
                db.instrument(VOCALS, 1L, "Vocals"), db.instrument(GUITAR, 1L, "Guitar"));
        when(db.instrumentRepo.findByGroupIdAndDeleteFlagFalse(1L)).thenReturn(mine);
        roster(DRUMS,  gm("D1", 1), gm("D2", 2), gm("D3", 3));
        roster(VOCALS, gm("V1", 1), gm("V1b", 1), gm("V2", 2));          // two people share order 1
        roster(GUITAR, gm("Nobody", null));                              // no rotation order
        controller = new WorshipPlanningController(db.groupRepo, db.instrumentRepo, db.groupMemberRepo,
                db.assignmentRepo, db.assignmentMemberRepo, db.songRepo);
    }

    @AfterEach void close() { clock.close(); }

    // ── helpers ──────────────────────────────────────────────────────────────
    private void today(String d) { clock.when(AppClock::today).thenReturn(LocalDate.parse(d)); }

    private void roster(long instrument, WorshipGroupMember... people) {
        when(db.groupMemberRepo.findByInstrumentIdAndDeleteFlagFalseOrderByRotationOrderAsc(instrument))
                .thenReturn(List.of(people));
    }
    private static WorshipGroupMember gm(String name, Integer order) {
        WorshipGroupMember m = new WorshipGroupMember(); m.setMemberName(name); m.setRotationOrder(order); return m;
    }
    private static MockHttpServletRequest as(String clientId, String role, String privileges) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", clientId); s.setAttribute("username", "u@" + clientId); s.setAttribute("role", role);
        if (privileges != null) s.setAttribute("privileges", privileges);
        req.setSession(s);
        return req;
    }
    private static MockHttpServletRequest staff() { return as(OURS, "Admin", null); }
    private static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Generates with the real /auto-assign and saves the rows exactly as the page does. */
    @SuppressWarnings("unchecked")
    private void generate(String start, int weeks, int startOrder) {
        for (Map<String, Object> row : (List<Map<String, Object>>) controller.autoAssign(body("groupId", 1, "dayOfWeek", 7,
                "startDate", start, "weeks", weeks, "startOrder", startOrder), staff()).getBody()) {
            List<Map<String, Object>> people = new ArrayList<>();
            for (Map<String, Object> slot : (List<Map<String, Object>>) row.get("slots"))
                for (Map<String, Object> m : (List<Map<String, Object>>) slot.get("members"))
                    people.add(body("instrumentId", slot.get("instrumentId"), "memberName", m.get("memberName"), "sortOrder", m.get("sortOrder")));
            save((String) row.get("assignmentDate"), "auto", people);
        }
    }
    private void save(String date, String type, List<Map<String, Object>> people) {
        controller.saveAssignment(body("groupId", 1, "assignmentDate", date, "assignmentType", type, "members", people), staff());
    }
    private static Map<String, Object> on(long inst, String name) { return body("instrumentId", inst, "memberName", name, "sortOrder", 0); }

    @SuppressWarnings("unchecked")
    private Map<String, Object> preview(Object... kv) {
        ResponseEntity<?> r = controller.previewExtension(body(kv), staff());
        assertThat(r.getStatusCode().value()).as(String.valueOf(r.getBody())).isEqualTo(200);
        return (Map<String, Object>) r.getBody();
    }
    private ResponseEntity<?> extend(Object... kv) { return controller.extendSchedule(body(kv), staff()); }
    private static String code(ResponseEntity<?> r) { return (String) ((Map<?, ?>) r.getBody()).get("code"); }

    private List<String> dates(String type) {
        return db.active().stream().filter(a -> type.equals(a.getAssignmentType()))
                .map(a -> a.getAssignmentDate().toString()).sorted().toList();
    }
    private List<String> who(String date, long inst) {
        WorshipAssignment a = db.active().stream().filter(x -> "auto".equals(x.getAssignmentType())
                && x.getAssignmentDate().toString().equals(date)).findFirst().orElseThrow();
        return db.membersOf(a.getId()).stream().filter(m -> m.getInstrumentId() == inst)
                .map(WorshipAssignmentMember::getMemberName).toList();
    }
    /** Every stored field of every assignment and person, as text. */
    private List<String> snapshot() {
        List<String> all = new ArrayList<>();
        db.assignments.values().forEach(a -> all.add(a.toString()));
        db.members.values().forEach(m -> all.add(m.toString()));
        return all;
    }

    // ── tests ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("English Worship through Feb 21, 2027 + 3 weeks = Feb 28, Mar 7, Mar 14 only; earlier dates identical; rotation continues")
    void theExample() {
        generate("2027-01-03", 8, 2);
        assertThat(dates("auto")).last().isEqualTo("2027-02-21");
        save("2027-01-24", "auto", List.of(on(DRUMS, "Guest Drummer"), on(VOCALS, "V2"), on(GUITAR, "Added By Hand")));
        List<String> before = snapshot();

        Map<String, Object> p = preview("groupId", 1, "weeks", 3);
        assertThat(p.get("lastDate")).isEqualTo("2027-02-21");
        assertThat(snapshot()).as("preview writes nothing").isEqualTo(before);
        clearInvocations(db.assignmentRepo, db.assignmentMemberRepo);

        assertThat(extend("groupId", 1, "weeks", 3, "lastDate", "2027-02-21").getStatusCode().value()).isEqualTo(200);

        assertThat(dates("auto")).hasSize(11).endsWith("2027-02-21", "2027-02-28", "2027-03-07", "2027-03-14");
        assertThat(snapshot()).as("every earlier row and person is untouched").startsWith(before.subList(0, 8).toArray(new String[0])).containsAll(before);
        verify(db.assignmentMemberRepo, never()).deleteByAssignmentId(anyLong());
        verify(db.assignmentRepo, times(3)).save(any());
        // 8 weeks from order 2: Feb 21 = D3, so the next are D1, D2, D3
        assertThat(who("2027-02-21", DRUMS)).containsExactly("D3");
        assertThat(who("2027-02-28", DRUMS)).containsExactly("D1");
        assertThat(who("2027-03-07", DRUMS)).containsExactly("D2");
        assertThat(who("2027-03-14", DRUMS)).containsExactly("D3");
        // a shared order stays together
        assertThat(who("2027-02-21", VOCALS)).containsExactly("V1", "V1b");
        assertThat(who("2027-02-28", VOCALS)).containsExactly("V2");
        assertThat(who("2027-03-07", VOCALS)).containsExactly("V1", "V1b");
        assertThat(who("2027-02-28", GUITAR)).isEmpty();
        assertThat(p.get("warnings").toString()).contains("Guitar has nobody with a rotation order");
    }

    @Test
    @DisplayName("extending = generating the longer schedule in one go, for every length and starting order")
    void sameAsOneLongGenerate() {
        for (int start = 1; start <= 3; start++) for (int weeks = 1; weeks <= 9; weeks++) {
            db.assignments.clear(); db.members.clear();
            generate("2027-01-03", weeks + 5, start);
            Map<String, List<String>> whole = new TreeMap<>();
            for (String d : dates("auto")) whole.put(d, who(d, DRUMS));
            db.assignments.clear(); db.members.clear();
            generate("2027-01-03", weeks, start);
            assertThat(extend("groupId", 1, "weeks", 5, "lastDate", dates("auto").get(weeks - 1)).getStatusCode().value()).isEqualTo(200);
            Map<String, List<String>> joined = new TreeMap<>();
            for (String d : dates("auto")) joined.put(d, who(d, DRUMS));
            assertThat(joined).as("start %d, %d weeks", start, weeks).isEqualTo(whole);
        }
    }

    @Test
    @DisplayName("one or two hand-made swaps, even on the last date, do not move the rotation")
    void swapsDoNotMoveTheRotation() {
        generate("2027-01-03", 8, 1);                                    // D1 D2 D3 D1 D2 D3 D1 D2
        save("2027-02-21", "auto", List.of(on(DRUMS, "D1"), on(VOCALS, "V2")));
        save("2027-02-14", "auto", List.of(on(DRUMS, "D2"), on(VOCALS, "V1"), on(VOCALS, "V1b")));
        extend("groupId", 1, "weeks", 1, "lastDate", "2027-02-21");
        assertThat(who("2027-02-28", DRUMS)).containsExactly("D3");
    }

    @Test
    @DisplayName("roster changes: a removed or added member does not stop the rotation from being read")
    void rosterChanges() {
        generate("2027-01-03", 8, 1);
        roster(DRUMS, gm("D1", 1), gm("D2", 2), gm("New", 2), gm("D3", 3));
        extend("groupId", 1, "weeks", 3, "lastDate", "2027-02-21");
        assertThat(who("2027-02-28", DRUMS)).containsExactly("D3");
        assertThat(who("2027-03-14", DRUMS)).containsExactly("D2", "New");
    }

    @Test
    @DisplayName("unreadable position: nothing is saved until a starting order is chosen; a chosen order always wins")
    void startingOrder() {
        for (String d : List.of("2027-01-03", "2027-01-10")) save(d, "auto", List.of(on(DRUMS, "Visitor"), on(VOCALS, "V2")));
        Map<String, Object> p = preview("groupId", 1, "weeks", 2);
        assertThat(p.get("rotation").toString()).contains("needsStart=true");
        assertThat(code(extend("groupId", 1, "weeks", 2, "lastDate", "2027-01-10"))).isEqualTo("START_ORDER_REQUIRED");
        assertThat(dates("auto")).hasSize(2);
        assertThat(extend("groupId", 1, "weeks", 2, "lastDate", "2027-01-10",
                "startOrders", Map.of("10", 3, "11", 1)).getStatusCode().value()).isEqualTo(200);
        assertThat(who("2027-01-17", DRUMS)).containsExactly("D3");
        assertThat(who("2027-01-24", DRUMS)).containsExactly("D1");
        assertThat(who("2027-01-17", VOCALS)).containsExactly("V1", "V1b");
        assertThat(code(extend("groupId", 1, "weeks", 1, "lastDate", "2027-01-24", "startOrders", Map.of("10", 9)))).isEqualTo("BAD_INPUT");
    }

    @Test
    @DisplayName("end date and left-out dates; the rotation carries on with the next date that is used")
    void untilDateAndSkips() {
        generate("2027-01-03", 3, 1);                                    // … D3 on Jan 17
        Map<String, Object> p = preview("groupId", 1, "untilDate", "2027-02-16", "skipDates", List.of("2027-01-31"));
        assertThat(p.get("skippedDates")).isEqualTo(List.of("2027-01-31"));
        extend("groupId", 1, "untilDate", "2027-02-16", "skipDates", List.of("2027-01-31"), "lastDate", "2027-01-17");
        assertThat(dates("auto")).endsWith("2027-01-24", "2027-02-07", "2027-02-14").doesNotContain("2027-01-31");
        assertThat(who("2027-01-24", DRUMS)).containsExactly("D1");
        assertThat(who("2027-02-07", DRUMS)).containsExactly("D2");
        assertThat(code(extend("groupId", 1, "weeks", 1, "skipDates", List.of("2027-02-21"), "lastDate", "2027-02-14"))).isEqualTo("NO_DATES");
    }

    @Test
    @DisplayName("a date skipped after generating keeps its turn; one left out when generating (stored empty) used none")
    void skippedDatesInHistory() {
        generate("2027-01-03", 4, 1);                                    // D1 D2 D3 D1
        controller.setSkipped(db.active().get(2).getId(), body("skipped", true), staff());
        controller.saveAssignment(body("groupId", 1, "assignmentDate", "2027-01-31", "assignmentType", "auto",
                "skipped", true, "members", List.of()), staff());
        WorshipAssignment placeholder = db.active().get(4);
        assertThat(placeholder.isSkipped()).isTrue();
        controller.saveAssignment(body("groupId", 1, "assignmentDate", "2027-01-03", "assignmentType", "auto",
                "skipped", true, "members", List.of(on(DRUMS, "D1"))), staff());
        assertThat(db.active().get(0).isSkipped()).as("saving an existing date never skips it").isFalse();
        extend("groupId", 1, "weeks", 1, "lastDate", "2027-01-31");
        assertThat(who("2027-02-07", DRUMS)).containsExactly("D2");
    }

    @Test
    @DisplayName("clicking twice or a schedule changed since the preview: refused, nothing added")
    void noDuplicates() {
        generate("2027-01-03", 4, 1);
        assertThat(extend("groupId", 1, "weeks", 2, "lastDate", "2027-01-24").getStatusCode().value()).isEqualTo(200);
        List<String> after = snapshot();
        ResponseEntity<?> again = extend("groupId", 1, "weeks", 2, "lastDate", "2027-01-24");
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(code(again)).isEqualTo("SCHEDULE_CHANGED");
        assertThat(code(extend("groupId", 1, "weeks", 2))).isEqualTo("SCHEDULE_CHANGED");   // no preview at all
        assertThat(snapshot()).isEqualTo(after);
        assertThat(dates("auto")).doesNotHaveDuplicates().hasSize(6);
    }

    @Test
    @DisplayName("no schedule, past schedule, too far ahead, bad input, nobody in rotation")
    void messages() {
        assertThat(code(controller.previewExtension(body("groupId", 1, "weeks", 3), staff()))).isEqualTo("NO_SCHEDULE");
        save("2027-01-10", "manual", List.of(on(DRUMS, "D1")));
        assertThat(code(controller.previewExtension(body("groupId", 1, "weeks", 3), staff())))
                .as("a manual schedule is never extended").isEqualTo("NO_SCHEDULE");
        generate("2026-11-01", 4, 1);                                    // D1 D2 D3 D1, ends Nov 22
        Map<String, Object> p = preview("groupId", 1, "weeks", 2);
        assertThat(p.get("rows").toString()).contains("2027-01-03", "2027-01-10").doesNotContain("2026-");
        assertThat(p.get("warnings").toString()).contains("ended on November 22, 2026", "manual assignment on Jan 10");
        extend("groupId", 1, "weeks", 1, "lastDate", "2026-11-22");
        assertThat(who("2027-01-03", DRUMS)).containsExactly("D2");
        for (Object bad : new Object[] { 0, 53, "x", -1 })
            assertThat(code(controller.previewExtension(body("groupId", 1, "weeks", bad), staff()))).isEqualTo("BAD_INPUT");
        assertThat(code(controller.previewExtension(body("groupId", 1, "untilDate", "nope"), staff()))).isEqualTo("BAD_INPUT");
        assertThat(code(controller.previewExtension(body("groupId", 1, "untilDate", "2027-01-04"), staff()))).isEqualTo("BAD_INPUT");
        assertThat(code(controller.previewExtension(body("groupId", 1, "weeks", 52), staff()))).isEqualTo("TOO_FAR");
        roster(DRUMS, gm("D1", null)); roster(VOCALS);
        assertThat(code(controller.previewExtension(body("groupId", 1, "weeks", 1), staff()))).isEqualTo("NO_ROTATION");
    }

    @Test
    @DisplayName("one person on two instruments the same day is reported, once per pair, with the dates")
    void doubleBooked() {
        roster(VOCALS, gm("d1 ", 1), gm("V2", 2));
        generate("2027-01-03", 6, 1);
        String w = preview("groupId", 1, "weeks", 6).get("warnings").toString();
        assertThat(w).contains("is on both Drums and Vocals on Feb 14");
    }

    @Test
    @DisplayName("another church's group is 404; a login without the worship permission is refused; nothing is written")
    void access() {
        generate("2027-01-03", 2, 1);
        List<String> before = snapshot();
        assertThat(controller.extendSchedule(body("groupId", 1, "weeks", 1, "lastDate", "2027-01-10"), as(THEIRS, "Admin", null)).getStatusCode().value()).isEqualTo(404);
        assertThat(controller.previewExtension(body("groupId", 2, "weeks", 1), staff()).getStatusCode().value()).isEqualTo(404);
        for (MockHttpServletRequest r : List.of(as(OURS, "Accountant", null), as(OURS, "Admin", "{\"general.worshipplanning\":false}"))) {
            assertThat(controller.previewExtension(body("groupId", 1, "weeks", 1), r).getStatusCode().value()).isEqualTo(403);
            assertThat(controller.extendSchedule(body("groupId", 1, "weeks", 1, "lastDate", "2027-01-10"), r).getStatusCode().value()).isEqualTo(403);
        }
        assertThat(snapshot()).isEqualTo(before);
    }
}
