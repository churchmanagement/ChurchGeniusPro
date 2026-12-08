package com.churchgeniuspro.controller;

import com.churchgeniuspro.home.HomeSummaryService;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.function.Function;

/**
 * Data for the home page's Follow-ups, Prayer requests and This Sunday sections
 * (2026-12-07). Three read-only calls, one per section, so each can carry its own
 * permission: {@code PermissionApiCatalog} requires {@code more.followups},
 * {@code general.ministry.prayer} and {@code general.ministry.worship} — the same keys
 * that guard the three pages. A login without the page does not get the section.
 * Staff logins only; the Member Portal has its own home.
 */
@RestController
@RequestMapping("/api/home")
public class HomeSummaryController {

    private final HomeSummaryService service;

    public HomeSummaryController(HomeSummaryService service) {
        this.service = service;
    }

    private ResponseEntity<?> answer(HttpServletRequest request, Function<String, Map<String, Object>> body) {
        if (RoleGuard.requireStaffAdminOrUser(request) != null) {
            return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
        }
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        return ResponseEntity.ok(body.apply(clientId));
    }

    @GetMapping("/followups")
    public ResponseEntity<?> followUps(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object role = session == null ? null : session.getAttribute("role");
        boolean admin = "SuperAdmin".equals(role) || "Admin".equals(role) || RoleGuard.isChurch(request);
        return answer(request, c -> service.followUps(c, SessionUtil.getUsername(request), admin));
    }

    @GetMapping("/prayer")
    public ResponseEntity<?> prayer(HttpServletRequest request) {
        return answer(request, service::prayer);
    }

    @GetMapping("/next-service")
    public ResponseEntity<?> nextService(HttpServletRequest request) {
        return answer(request, service::nextService);
    }
}
