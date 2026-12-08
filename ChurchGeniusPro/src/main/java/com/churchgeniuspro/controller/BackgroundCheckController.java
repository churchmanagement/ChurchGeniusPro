package com.churchgeniuspro.controller;

import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import com.churchgeniuspro.volunteer.BackgroundCheckService;
import com.churchgeniuspro.volunteer.BackgroundCheckService.CheckException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * Background-check tracking (2026-12-08) — see {@link BackgroundCheckService}.
 *
 * <p>Admin logins only, through the same gate as the rest of the Volunteers admin API
 * ({@link RoleGuard#requireAdmin}). A volunteer cannot see or change their own check here:
 * there is no member-facing endpoint.
 */
@RestController
@RequestMapping("/api/volunteers/background-checks")
public class BackgroundCheckController {

    private final BackgroundCheckService service;

    public BackgroundCheckController(BackgroundCheckService service) { this.service = service; }

    private static ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("error", "Access denied")); }
    private static ResponseEntity<?> bad(String message) { return ResponseEntity.badRequest().body(Map.of("error", message)); }

    private static String admin(HttpServletRequest req) {
        return RoleGuard.requireAdmin(req) != null ? null : SessionUtil.getAppClientId(req);
    }

    private static LocalDate date(Object v) {
        try { return v == null || v.toString().isBlank() ? null : LocalDate.parse(v.toString().trim()); }
        catch (Exception e) { throw new CheckException("That date is not valid."); }
    }

    private static String text(Object v) { return v == null ? null : v.toString(); }

    @GetMapping
    public ResponseEntity<?> overview(HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        return ResponseEntity.ok(service.overview(cid, AppClock.today()));
    }

    /** Body: {@code {memberId, status, provider?, checkDate?, expiryDate?, note?}}. */
    @PostMapping
    public ResponseEntity<?> save(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            if (!(body.get("memberId") instanceof Number member)) return bad("Choose a volunteer.");
            HttpSession s = req.getSession(false);
            Object user = s == null ? null : s.getAttribute("username");
            return ResponseEntity.ok(service.save(cid, member.intValue(), text(body.get("status")), text(body.get("provider")),
                    date(body.get("checkDate")), date(body.get("expiryDate")), text(body.get("note")), user == null ? null : user.toString(), AppClock.today()));
        } catch (CheckException e) { return bad(e.getMessage()); }
    }

    /** Body: {@code {required: true|false}}. */
    @PostMapping("/roles/{roleId}")
    public ResponseEntity<?> role(@PathVariable Long roleId, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = admin(req);
        if (cid == null) return denied();
        try {
            service.setRoleRequirement(cid, roleId, body != null && Boolean.TRUE.equals(body.get("required")));
            return ResponseEntity.ok(Map.of("success", true));
        } catch (CheckException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }
}
