package com.churchgeniuspro.controller;

import com.churchgeniuspro.service.SetupChecklistService;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/setup-checklist} — the dashboard's "Getting started" card.
 *
 * <p>Behind the normal session check (it is not on the public whitelist). Only an
 * Admin, SuperAdmin or the church owner of a NEW church gets steps; everyone else gets
 * {@code applicable: false} and nothing about the church. The church is always the
 * signed-in session's own — there is no parameter to ask about another one.
 */
@RestController
public class SetupChecklistController {

    private static final Logger LOG = LoggerFactory.getLogger(SetupChecklistController.class);

    private final SetupChecklistService service;

    public SetupChecklistController(SetupChecklistService service) {
        this.service = service;
    }

    @GetMapping("/api/setup-checklist")
    public ResponseEntity<Map<String, Object>> checklist(HttpServletRequest request) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applicable", false);
        try {
            if (!SessionUtil.isAdminLike(request)) return ResponseEntity.ok(out);
            String clientId = RoleGuard.clientId(request);
            if (clientId == null || clientId.isBlank() || !service.isNewAccount(clientId)) return ResponseEntity.ok(out);

            List<SetupChecklistService.Step> steps = service.steps(clientId);
            long done = steps.stream().filter(SetupChecklistService.Step::done).count();
            out.put("applicable", done < steps.size());          // finished = nothing left to show
            out.put("done", done);
            out.put("total", steps.size());
            out.put("steps", steps.stream().map(SetupChecklistService.Step::toMap).toList());
        } catch (Exception e) {
            // The checklist is a convenience: a failure hides it, it never breaks the dashboard.
            LOG.warn("Setup checklist unavailable: {}", e.getClass().getSimpleName());
            out.clear();
            out.put("applicable", false);
        }
        return ResponseEntity.ok(out);
    }
}
