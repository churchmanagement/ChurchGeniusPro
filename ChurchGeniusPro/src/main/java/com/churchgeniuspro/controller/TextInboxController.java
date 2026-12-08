package com.churchgeniuspro.controller;

import com.churchgeniuspro.textinbox.TextInboxAccess;
import com.churchgeniuspro.textinbox.TextInboxService;
import com.churchgeniuspro.textinbox.TextInboxService.InboxException;
import com.churchgeniuspro.util.RoleGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;

/**
 * Two-way texting (2026-12-08) — see {@link TextInboxService}.
 *
 * <p>The church's inbox ({@code /textInbox}, {@code /api/text-inbox/**}) is for logins that
 * pass {@link TextInboxAccess}; the church is always the session's. The number assignments
 * ({@code /api/serviceadmin/sms-numbers/**}) are for the Service Admin only.
 */
@Controller
public class TextInboxController {

    private final TextInboxService service;

    public TextInboxController(TextInboxService service) { this.service = service; }

    private static ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("error", "Access denied")); }
    private static ResponseEntity<?> bad(String message) { return ResponseEntity.badRequest().body(Map.of("error", message)); }
    private static String text(Object v) { return v == null ? null : v.toString(); }

    // ---------------------------------------------------------------- church inbox

    @GetMapping("/textInbox")
    public String page(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s == null || (s.getAttribute("username") == null && s.getAttribute("memberId") == null)) return RoleGuard.REDIRECT_LOGIN;
        return TextInboxAccess.clientId(req) == null ? RoleGuard.FORWARD_ACCESS_DENIED : "forward:/textInbox.html";
    }

    @ResponseBody
    @GetMapping("/api/text-inbox")
    public ResponseEntity<?> conversations(HttpServletRequest req) {
        String cid = TextInboxAccess.clientId(req);
        if (cid == null) return denied();
        return ResponseEntity.ok(service.conversations(cid));
    }

    @ResponseBody
    @GetMapping("/api/text-inbox/unread")
    public ResponseEntity<?> unread(HttpServletRequest req) {
        String cid = TextInboxAccess.clientId(req);
        if (cid == null) return denied();
        return ResponseEntity.ok(Map.of("unread", service.unread(cid)));
    }

    @ResponseBody
    @GetMapping("/api/text-inbox/thread")
    public ResponseEntity<?> thread(@RequestParam("phone") String phone, HttpServletRequest req) {
        String cid = TextInboxAccess.clientId(req);
        if (cid == null) return denied();
        try { return ResponseEntity.ok(service.thread(cid, phone)); }
        catch (InboxException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }

    /** Body: {@code {phone, body}}. */
    @ResponseBody
    @PostMapping("/api/text-inbox/reply")
    public ResponseEntity<?> reply(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String cid = TextInboxAccess.clientId(req);
        if (cid == null) return denied();
        try {
            Object user = req.getSession(false).getAttribute("username");
            return ResponseEntity.ok(service.reply(cid, text(body == null ? null : body.get("phone")), text(body == null ? null : body.get("body")),
                    user == null ? null : user.toString()));
        } catch (InboxException e) { return bad(e.getMessage()); }
    }

    // ---------------------------------------------------------------- Service Admin: dedicated numbers

    private static String serviceAdmin(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s == null || !"ServiceAdmin".equals(s.getAttribute("role"))) return null;
        Object u = s.getAttribute("username");
        return u == null ? "ServiceAdmin" : u.toString();
    }

    private static ResponseEntity<?> notServiceAdmin() { return ResponseEntity.status(401).body(Map.of("error", "Not signed in as Service Admin")); }

    @ResponseBody
    @GetMapping("/api/serviceadmin/sms-numbers")
    public ResponseEntity<?> numbers(HttpServletRequest req) {
        if (serviceAdmin(req) == null) return notServiceAdmin();
        return ResponseEntity.ok(service.assignedNumbers());
    }

    /** Body: {@code {clientId, phoneNumber, note?}}. */
    @ResponseBody
    @PostMapping("/api/serviceadmin/sms-numbers")
    public ResponseEntity<?> assign(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        String by = serviceAdmin(req);
        if (by == null) return notServiceAdmin();
        try {
            return ResponseEntity.ok(service.assign(text(body == null ? null : body.get("clientId")), text(body == null ? null : body.get("phoneNumber")),
                    text(body == null ? null : body.get("note")), by));
        } catch (InboxException e) { return bad(e.getMessage()); }
    }

    @ResponseBody
    @DeleteMapping("/api/serviceadmin/sms-numbers/{id}")
    public ResponseEntity<?> unassign(@PathVariable Long id, HttpServletRequest req) {
        if (serviceAdmin(req) == null) return notServiceAdmin();
        try { service.unassign(id); return ResponseEntity.ok(Map.of("success", true)); }
        catch (InboxException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }
}
