package com.churchgeniuspro.controller;

import com.churchgeniuspro.service.MemberMergeService;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Possible duplicate people and merging two of them (Admin → Families, 2026-12-07).
 *
 * <p>Staff administrators only: SuperAdmin, Admin or the church-owner login, and the
 * same {@code admin.family.delete} permission that removing a person needs — a merge
 * removes one. Never a Member Portal session. The church is always the session's own.
 */
@RestController
public class MemberMergeController {

    private static final Logger LOG = LoggerFactory.getLogger(MemberMergeController.class);

    private final MemberMergeService service;

    public MemberMergeController(MemberMergeService service) {
        this.service = service;
    }

    private static ResponseEntity<Map<String, Object>> gate(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute("username") == null || SessionUtil.getAppClientId(request) == null) {
            return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        }
        if ("Member".equals(session.getAttribute("role")) || !SessionUtil.isAdminLike(request)
                || RoleGuard.requirePermission(request, "admin.family.delete") != null) {
            return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
        }
        return null;
    }

    @GetMapping("/api/families/duplicates")
    public ResponseEntity<?> duplicates(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        String church = SessionUtil.getAppClientId(request);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pairs", service.possibleDuplicates(church));
        out.put("recentMerges", service.history(church));
        return ResponseEntity.ok(out);
    }

    @GetMapping("/api/families/merge/preview")
    public ResponseEntity<?> preview(@RequestParam Integer keepId, @RequestParam Integer removeId, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            return ResponseEntity.ok(service.preview(SessionUtil.getAppClientId(request), keepId, removeId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/api/families/merge")
    public ResponseEntity<?> merge(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            Integer keep = body.get("keepId") instanceof Number n ? n.intValue() : null;
            Integer remove = body.get("removeId") instanceof Number n ? n.intValue() : null;
            if (!Boolean.TRUE.equals(body.get("confirmed"))) {
                return ResponseEntity.badRequest().body(Map.of("error", "Review what will move, then confirm the merge."));
            }
            return ResponseEntity.ok(service.merge(SessionUtil.getAppClientId(request), keep, remove, SessionUtil.getUsername(request)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (RuntimeException e) {
            // The transaction rolled back: nothing was changed.
            LOG.error("People merge failed and was rolled back: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(500).body(Map.of("error", "The merge could not be completed and nothing was changed. Please try again."));
        }
    }
}
