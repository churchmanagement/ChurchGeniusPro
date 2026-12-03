package com.churchgeniuspro.controller;

import com.churchgeniuspro.service.DeletedAccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Service Admin → Deleted Accounts (2026-12-03): logins their own user closed, with Restore.
 *
 * <pre>
 *  GET  /api/serviceadmin/deleted-accounts
 *  POST /api/serviceadmin/deleted-accounts/{id}/restore
 * </pre>
 * Behind ServiceAdminAuthFilter; the session is checked here as well.
 */
@RestController
public class DeletedAccountAdminController {

    private static final ExecutorService MAIL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "login-restored-mail");
        t.setDaemon(true);
        return t;
    });

    private final DeletedAccountService deleted;

    public DeletedAccountAdminController(DeletedAccountService deleted) { this.deleted = deleted; }

    private static String serviceAdmin(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null || s.getAttribute("serviceAdminId") == null) return null;
        Object u = s.getAttribute("serviceAdminUsername");
        return u == null ? "service-admin" : "service-admin:" + u;
    }

    @GetMapping("/api/serviceadmin/deleted-accounts")
    public ResponseEntity<?> list(HttpServletRequest request) {
        if (serviceAdmin(request) == null) return ResponseEntity.status(401).body(Map.of("error", "Service admin login required"));
        return ResponseEntity.ok(Map.of("accounts", deleted.list()));
    }

    @PostMapping("/api/serviceadmin/deleted-accounts/{id}/restore")
    public ResponseEntity<?> restore(@PathVariable Integer id, HttpServletRequest request) {
        String actor = serviceAdmin(request);
        if (actor == null) return ResponseEntity.status(401).body(Map.of("error", "Service admin login required"));
        String username = deleted.list().stream()
                .filter(a -> id != null && id.equals(((Number) a.get("id")).intValue()))
                .map(a -> String.valueOf(a.get("username"))).findFirst().orElse(null);
        DeletedAccountService.Outcome out = deleted.restore(id, actor);
        if (!out.ok()) return ResponseEntity.status(out.status()).body(Map.of("error", out.error()));
        String to = out.email(), name = out.name(), church = out.church();
        MAIL.execute(() -> deleted.sendRestoredNotice(to, name, username, church));
        return ResponseEntity.ok(Map.of("success", true, "message", out.message()));
    }
}
