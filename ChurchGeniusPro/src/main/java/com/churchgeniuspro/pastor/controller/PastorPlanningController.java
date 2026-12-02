package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.service.PastorInsightsService;
import com.churchgeniuspro.pastor.service.PastorPlanningService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

/**
 * Pastor's Corner — preaching calendar ({@code pastor.calendar}), book library
 * ({@code pastor.books}), export data for the PDF/print layouts (sermon read access) and Preaching
 * History &amp; Insights ({@code pastor.insights}). Phases D and F.
 *
 * <p>Church events and meetings appear on the calendar, and can be linked to a sermon, only when
 * the login may open the Events / Meetings page ({@code general.events} / {@code general.meetings}).
 */
@Controller
public class PastorPlanningController {

    private final PastorPlanningService planning;
    private final PastorInsightsService insights;

    public PastorPlanningController(PastorPlanningService planning, PastorInsightsService insights) {
        this.planning = planning;
        this.insights = insights;
    }

    /* ── pages ── */

    @GetMapping("/pastorsCorner/calendar")
    public String calendarPage(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, PastorAccess.CALENDAR);
        return deny != null ? deny : "forward:/pastorCalendar.html";
    }

    @GetMapping("/pastorsCorner/books")
    public String booksPage(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, PastorAccess.BOOKS);
        return deny != null ? deny : "forward:/pastorBooks.html";
    }

    @GetMapping("/pastorsCorner/insights")
    public String insightsPage(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, PastorAccess.INSIGHTS);
        return deny != null ? deny : "forward:/pastorInsights.html";
    }

    static boolean mayEvents(HttpServletRequest r) {
        return PastorAccess.isChurch(r) || RoleGuard.requirePagePermission(r, "general.events") == null;
    }

    static boolean mayMeetings(HttpServletRequest r) {
        return PastorAccess.isChurch(r) || RoleGuard.requirePagePermission(r, "general.meetings") == null;
    }

    /* ── calendar ── */

    @GetMapping("/api/pastor/calendar")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> calendar(HttpServletRequest request, @RequestParam(required = false) String from,
                                                        @RequestParam(required = false) String to) {
        return PastorApi.run(request, v -> {
            LocalDate f = from == null ? AppClock.today().withDayOfMonth(1) : PastorPlanningService.parseDate(from, "Start date");
            LocalDate t = to == null ? f.plusMonths(1).minusDays(1) : PastorPlanningService.parseDate(to, "End date");
            Map<String, Object> m = new java.util.LinkedHashMap<>(planning.calendar(v, f, t, mayEvents(request), mayMeetings(request)));
            m.put("canEvents", mayEvents(request));
            m.put("canMeetings", mayMeetings(request));
            return m;
        }, PastorAccess.CALENDAR);
    }

    @PutMapping("/api/pastor/sermons/{id}/schedule")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> schedule(HttpServletRequest request, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> planning.schedule(v, id, body, mayEvents(request), mayMeetings(request)),
                PastorAccess.SERMONS);
    }

    @GetMapping("/api/pastor/schedule-targets")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> targets(HttpServletRequest request, @RequestParam String from, @RequestParam String to) {
        return PastorApi.run(request, v -> Map.of("targets", planning.targets(v, PastorPlanningService.parseDate(from, "Start date"),
                PastorPlanningService.parseDate(to, "End date"), mayEvents(request), mayMeetings(request))), PastorAccess.SERMONS);
    }

    /* ── export ── */

    @GetMapping("/api/pastor/sermons/{id}/export")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> export(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> planning.exportData(v, id), PastorAccess.SERMONS, PastorAccess.SERMONS_SHARED);
    }

    /* ── books ── */

    @GetMapping("/api/pastor/books")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> books(HttpServletRequest request, @RequestParam(required = false) String q) {
        return PastorApi.run(request, v -> Map.of("books", planning.books(v, q)), PastorAccess.BOOKS, PastorAccess.SERMONS);
    }

    @GetMapping("/api/pastor/books/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> book(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> planning.bookDetail(v, id), PastorAccess.BOOKS);
    }

    @PostMapping("/api/pastor/books")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> createBook(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> planning.saveBook(v, null, body), PastorAccess.BOOKS);
    }

    @PutMapping("/api/pastor/books/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> updateBook(HttpServletRequest request, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> planning.saveBook(v, id, body), PastorAccess.BOOKS);
    }

    @DeleteMapping("/api/pastor/books/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> deleteBook(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> planning.deleteBook(v, id), PastorAccess.BOOKS);
    }

    @PostMapping("/api/pastor/books/{id}/notes")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> addNote(HttpServletRequest request, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> planning.addNote(v, id, body), PastorAccess.BOOKS);
    }

    @DeleteMapping("/api/pastor/books/{id}/notes/{noteId}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> deleteNote(HttpServletRequest request, @PathVariable long id, @PathVariable long noteId) {
        return PastorApi.run(request, v -> planning.deleteNote(v, id, noteId), PastorAccess.BOOKS);
    }

    @GetMapping("/api/pastor/sermons/{id}/books")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> sermonBooks(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> Map.of("books", planning.sermonBooks(v, id)), PastorAccess.SERMONS);
    }

    @PostMapping("/api/pastor/sermons/{id}/books")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> linkBook(HttpServletRequest request, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> planning.linkBook(v, id, PastorApi.lng(body.get("bookId")) == null ? -1 : PastorApi.lng(body.get("bookId")),
                PastorApi.str(body.get("pages")), !Boolean.FALSE.equals(body.get("linked"))), PastorAccess.SERMONS);
    }

    /* ── insights ── */

    @GetMapping("/api/pastor/insights")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> insights(HttpServletRequest request, @RequestParam(required = false) String scope) {
        return PastorApi.run(request, v -> insights.insights(v, scope), PastorAccess.INSIGHTS);
    }
}
