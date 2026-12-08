package com.churchgeniuspro.controller;

import com.churchgeniuspro.repository.VolunteerBlockoutRepository;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Need;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.Pick;
import com.churchgeniuspro.volunteer.VolunteerSchedulingService.SchedulingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Volunteer auto-scheduling (2026-12-08) — see {@link VolunteerSchedulingService}.
 *
 * <p>Admin endpoints use the same gate as the rest of the Volunteers admin API
 * ({@link RoleGuard#requireAdmin}); the {@code /my/} endpoints are for the signed-in member
 * only and always act on the member in the session. Existing volunteer endpoints are untouched.
 */
@RestController
@RequestMapping("/api/volunteers")
public class VolunteerSchedulingController {

    private final VolunteerSchedulingService service;
    private final VolunteerBlockoutRepository blockouts;
    private final NamedParameterJdbcTemplate jdbc;

    public VolunteerSchedulingController(VolunteerSchedulingService service, VolunteerBlockoutRepository blockouts, NamedParameterJdbcTemplate jdbc) {
        this.service = service;
        this.blockouts = blockouts;
        this.jdbc = jdbc;
    }

    private static ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("error", "Access denied")); }
    private static ResponseEntity<?> bad(String message) { return ResponseEntity.badRequest().body(Map.of("error", message)); }

    private static String admin(HttpServletRequest req) {
        return RoleGuard.requireAdmin(req) != null ? null : SessionUtil.getAppClientId(req);
    }

    private static LocalDate date(Object v) {
        try { return v == null || v.toString().isBlank() ? null : LocalDate.parse(v.toString().trim()); }
        catch (Exception e) { throw new SchedulingException("That date is not valid."); }
    }

    private static Integer integer(Object v) {
        if (v instanceof Number n) return n.intValue();
        try { return v == null || v.toString().isBlank() ? null : Integer.valueOf(v.toString().trim()); }
        catch (NumberFormatException e) { throw new SchedulingException("That number is not valid."); }
    }

    private static String text(Object v) { return v == null ? null : v.toString(); }

    private static String who(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        Object u = s == null ? null : s.getAttribute("username");
        return u == null ? null : u.toString();
    }

    // ---------------------------------------------------------------- admin: schedule

    /** Body: {@code {date, roles:[{roleId, count}]}}. Proposes; writes nothing. */
    @PostMapping("/schedule/suggest")
    public ResponseEntity<?> suggest(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            List<Need> needs = new ArrayList<>();
            if (body.get("roles") instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> m)) continue;
                    Integer role = integer(m.get("roleId")), count = integer(m.get("count"));
                    if (role != null && count != null) needs.add(new Need(role, count));
                }
            }
            return ResponseEntity.ok(service.suggest(cid, date(body.get("date")), needs, AppClock.today()));
        } catch (SchedulingException e) { return bad(e.getMessage()); }
    }

    /** Body: {@code {date, eventId?, eventLabel?, shiftTime?, picks:[{roleId, memberId}]}}. Creates pending assignments. */
    @PostMapping("/schedule/apply")
    public ResponseEntity<?> apply(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            List<Pick> picks = new ArrayList<>();
            if (body.get("picks") instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> m)) continue;
                    Integer role = integer(m.get("roleId")), member = integer(m.get("memberId"));
                    if (role != null && member != null) picks.add(new Pick(role, member));
                }
            }
            Integer eventId = integer(body.get("eventId"));
            if (eventId != null) {
                Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM church_event WHERE id = :id AND app_client_id = :cid AND delete_flag = false",
                        new MapSqlParameterSource().addValue("id", eventId).addValue("cid", cid), Integer.class);
                if (n == null || n == 0) return ResponseEntity.status(404).body(Map.of("error", "Event not found"));
            }
            return ResponseEntity.ok(service.apply(cid, date(body.get("date")), eventId, text(body.get("eventLabel")), text(body.get("shiftTime")), picks, AppClock.today()));
        } catch (SchedulingException e) { return bad(e.getMessage()); }
    }

    /** Declined assignments still ahead with nobody in their place. */
    @GetMapping("/schedule/needs-replacement")
    public ResponseEntity<?> needsReplacement(HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        return ResponseEntity.ok(service.needsReplacement(cid, AppClock.today()));
    }

    /** Body: {@code {memberId?}} — omitted takes the first person in fair order. */
    @PostMapping("/schedule/replace/{assignmentId}")
    public ResponseEntity<?> replace(@PathVariable Long assignmentId, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            return ResponseEntity.ok(service.replace(cid, assignmentId, body == null ? null : integer(body.get("memberId")), AppClock.today()));
        } catch (SchedulingException e) { return bad(e.getMessage()); }
    }

    // ---------------------------------------------------------------- admin: unavailable dates

    @GetMapping("/blockouts")
    public ResponseEntity<?> blockouts(HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        Map<Integer, String> names = new HashMap<>();
        jdbc.query("SELECT fm.id, fm.first_name, fm.last_name FROM family_member fm JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid "
                + "WHERE fm.id IN (SELECT family_member_id FROM volunteer_blockout WHERE app_client_id = :cid AND delete_flag = false)",
                new MapSqlParameterSource().addValue("cid", cid),
                rs -> { names.put(rs.getInt(1), ((rs.getString(2) == null ? "" : rs.getString(2)) + " " + (rs.getString(3) == null ? "" : rs.getString(3))).trim()); });
        return ResponseEntity.ok(blockouts.findByAppClientIdAndDeleteFlagFalseAndEndDateGreaterThanEqualOrderByStartDateAsc(cid, AppClock.today()).stream().map(b -> {
            Map<String, Object> m = VolunteerSchedulingService.view(b);
            m.put("name", names.getOrDefault(b.getFamilyMemberId(), ""));
            return m;
        }).toList());
    }

    /** Body: {@code {memberId, from, to?, note?}}. */
    @PostMapping("/blockouts")
    public ResponseEntity<?> addBlockout(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            Integer memberId = integer(body.get("memberId"));
            if (memberId == null) return bad("Choose a volunteer.");
            return ResponseEntity.ok(VolunteerSchedulingService.view(service.addBlockout(cid, memberId, date(body.get("from")), date(body.get("to")),
                    text(body.get("note")), who(req), AppClock.today())));
        } catch (SchedulingException e) { return bad(e.getMessage()); }
    }

    @DeleteMapping("/blockouts/{id}")
    public ResponseEntity<?> removeBlockout(@PathVariable Long id, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try { service.removeBlockout(cid, id, null); return ResponseEntity.ok(Map.of("success", true)); }
        catch (SchedulingException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }

    // ---------------------------------------------------------------- member: my unavailable dates

    private static Integer memberId(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        return s != null && s.getAttribute("memberId") instanceof Number n ? n.intValue() : null;
    }

    @GetMapping("/my/blockouts")
    public ResponseEntity<?> myBlockouts(HttpServletRequest req) {
        Integer me = memberId(req);
        String cid = SessionUtil.getAppClientId(req);
        if (me == null || cid == null) return ResponseEntity.status(401).body(Map.of("error", "Not logged in"));
        return ResponseEntity.ok(blockouts.findByAppClientIdAndFamilyMemberIdAndDeleteFlagFalseAndEndDateGreaterThanEqualOrderByStartDateAsc(cid, me, AppClock.today())
                .stream().map(VolunteerSchedulingService::view).toList());
    }

    /** Body: {@code {from, to?, note?}} — always for the member in the session. */
    @PostMapping("/my/blockouts")
    public ResponseEntity<?> addMyBlockout(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Integer me = memberId(req);
        String cid = SessionUtil.getAppClientId(req);
        if (me == null || cid == null) return ResponseEntity.status(401).body(Map.of("error", "Not logged in"));
        try {
            return ResponseEntity.ok(VolunteerSchedulingService.view(service.addBlockout(cid, me, date(body.get("from")), date(body.get("to")),
                    text(body.get("note")), "member:" + me, AppClock.today())));
        } catch (SchedulingException e) { return bad(e.getMessage()); }
    }

    @DeleteMapping("/my/blockouts/{id}")
    public ResponseEntity<?> removeMyBlockout(@PathVariable Long id, HttpServletRequest req) {
        Integer me = memberId(req);
        String cid = SessionUtil.getAppClientId(req);
        if (me == null || cid == null) return ResponseEntity.status(401).body(Map.of("error", "Not logged in"));
        try { service.removeBlockout(cid, id, me); return ResponseEntity.ok(Map.of("success", true)); }
        catch (SchedulingException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }
}
