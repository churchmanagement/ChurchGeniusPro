package com.churchgeniuspro.controller;

import com.churchgeniuspro.care.CareListService;
import com.churchgeniuspro.care.CareListService.Access;
import com.churchgeniuspro.hibernate.CareListSubscription;
import com.churchgeniuspro.repository.CareListSubscriptionRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The weekly care list (2026-12-08) — see {@link CareListService}.
 *
 * <p>Who may see what is decided by {@link AiAccessPolicy}, the one place that already mirrors
 * every page's rule: the list itself needs Follow-Ups; "Missed lately" also needs Attendance;
 * "Giving changed" also needs Income. {@code PermissionApiCatalog} requires
 * {@code more.followups} on the path as well, and the plan's Follow-ups feature covers it.
 * Church-owner, Member Portal, Kids Portal and temporary-access sessions get nothing, exactly
 * as on the Follow-Ups page.
 */
@RestController
@RequestMapping("/api/care-list")
public class CareListController {

    private final CareListService service;
    private final CareListSubscriptionRepository subscriptions;
    private final AiAccessPolicy policy;

    public CareListController(CareListService service, CareListSubscriptionRepository subscriptions, AiAccessPolicy policy) {
        this.service = service;
        this.subscriptions = subscriptions;
        this.policy = policy;
    }

    /** What this session may see; {@link Access#none()} when it may not open Follow-Ups. */
    Access access(HttpServletRequest request, String clientId) {
        AiAccessPolicy.AiAccess a = policy.resolve(request, clientId);
        if (a == null || !a.followUps()) return Access.none();
        AiAccessPolicy.CrossAccess x = policy.crossAccess(request, clientId);
        return new Access(x != null && x.attendance(), true, a.incomeRecords(), true);
    }

    private static ResponseEntity<?> denied() {
        return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
    }

    @GetMapping
    public ResponseEntity<?> list(HttpServletRequest request) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        Access access = access(request, clientId);
        if (!access.any()) return denied();
        return ResponseEntity.ok(service.list(clientId, access, AppClock.today()));
    }

    /** The four numbers for the home page; a group the login may not see is left out. */
    @GetMapping("/counts")
    public ResponseEntity<?> counts(HttpServletRequest request) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        Access access = access(request, clientId);
        if (!access.any()) return denied();
        return ResponseEntity.ok(service.counts(clientId, access, AppClock.today()));
    }

    private static Integer appUserId(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        return s != null && s.getAttribute("appUserId") instanceof Integer id ? id : null;
    }

    private Map<String, Object> emailState(String clientId, Integer userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", userId != null);
        out.put("enabled", userId != null && subscriptions.existsByAppClientIdAndAppUserId(clientId, userId));
        return out;
    }

    /** Whether this login gets the Monday email. */
    @GetMapping("/email")
    public ResponseEntity<?> email(HttpServletRequest request) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        if (!access(request, clientId).any()) return denied();
        return ResponseEntity.ok(emailState(clientId, appUserId(request)));
    }

    /** Switches the Monday email on or off for this login only. Body: {@code {"enabled": true|false}}. */
    @PostMapping("/email")
    public ResponseEntity<?> setEmail(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        if (!access(request, clientId).any()) return denied();
        Integer userId = appUserId(request);
        if (userId == null) return ResponseEntity.badRequest().body(Map.of("error", "The Monday email is for staff logins."));
        boolean on = body != null && Boolean.TRUE.equals(body.get("enabled"));
        CareListSubscription row = subscriptions.findByAppClientIdAndAppUserId(clientId, userId).orElse(null);
        if (on && row == null) {
            row = new CareListSubscription();
            row.setAppClientId(clientId);
            row.setAppUserId(userId);
            row.setCreatedAt(LocalDateTime.now());
            subscriptions.save(row);
        } else if (!on && row != null) {
            subscriptions.delete(row);
        }
        return ResponseEntity.ok(emailState(clientId, userId));
    }
}
