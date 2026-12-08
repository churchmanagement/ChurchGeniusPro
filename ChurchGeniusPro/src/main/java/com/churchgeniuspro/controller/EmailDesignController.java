package com.churchgeniuspro.controller;

import com.churchgeniuspro.emaildesign.EmailDesignRenderer;
import com.churchgeniuspro.emaildesign.EmailDesignService;
import com.churchgeniuspro.util.ErrorResponses;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * The Compose Email designer's own API (2026-12-07): preview a design, and keep
 * designs for reuse. Sending stays with {@code /api/notify/send}.
 *
 * <p>{@code PermissionApiCatalog} requires the Compose Email permission
 * ({@code general.email}) for every method under this path; each endpoint also
 * applies the page's role gate. The church is always the session's own.
 */
@RestController
@RequestMapping("/api/email-designs")
public class EmailDesignController {

    private static final Logger LOG = LoggerFactory.getLogger(EmailDesignController.class);

    private final EmailDesignService service;

    public EmailDesignController(EmailDesignService service) {
        this.service = service;
    }

    private static ResponseEntity<Map<String, Object>> gate(HttpServletRequest request) {
        if (RoleGuard.requireAdminOrUser(request) != null) {
            return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
        }
        if (SessionUtil.getAppClientId(request) == null) {
            return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        }
        return null;
    }

    private static ResponseEntity<Map<String, Object>> bad(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v instanceof String s ? s : null;
    }

    @GetMapping
    public ResponseEntity<?> list(HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        return ResponseEntity.ok(service.list(SessionUtil.getAppClientId(request)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            return ResponseEntity.ok(service.get(id, SessionUtil.getAppClientId(request)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping
    public ResponseEntity<?> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            Object rawId = body == null ? null : body.get("id");
            Long id = rawId instanceof Number n ? n.longValue() : null;
            return ResponseEntity.ok(service.save(id, str(body, "name"), str(body, "design"),
                    SessionUtil.getAppClientId(request), SessionUtil.getUsername(request)));
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        } catch (Exception e) {
            return ErrorResponses.internal(LOG, "Could not save the email design", e);
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            service.delete(id, SessionUtil.getAppClientId(request));
            return ResponseEntity.ok(Map.of("success", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        }
    }

    /** The exact body a send would produce, with images embedded so the page can show it. */
    @PostMapping("/preview")
    public ResponseEntity<?> preview(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            EmailDesignRenderer.Rendered r = EmailDesignRenderer.forPreview(str(body, "design"));
            return ResponseEntity.ok(Map.of("html", r.html(), "images", r.images().size()));
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        }
    }
}
