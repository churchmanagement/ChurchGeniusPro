package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportAccess.Eligibility;
import com.churchgeniuspro.emailreport.EmailReportSettingsService.Refusal;
import com.churchgeniuspro.util.PublicSendLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Email Reports — each staff login's own settings, and the Service Admin's switch (2026-12-25).
 *
 * <p>A staff login reads and changes only its own row: the church and the login always come
 * from the session, never from the request. The page and its API are for ordinary staff
 * sign-ins only (see {@link EmailReportAccess#isStaffSession}).
 */
@Controller
public class EmailReportController {

    private static final Logger log = LoggerFactory.getLogger(EmailReportController.class);

    private final EmailReportSettingsService service;
    private final EmailReportAccess access;
    private final PublicSendLimiter limiter;
    private final EmailReportService reports;

    public EmailReportController(EmailReportSettingsService service, EmailReportAccess access, PublicSendLimiter limiter, EmailReportService reports) {
        this.reports = reports;
        this.service = service;
        this.access = access;
        this.limiter = limiter;
    }

    // ── page ────────────────────────────────────────────────────────────────

    @GetMapping("/emailReports")
    public String page(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null || s.getAttribute("username") == null) return "redirect:/";
        if (!EmailReportAccess.isStaffSession(request)) return "forward:/access-denied.html";
        return "forward:/emailReports.html";
    }

    // ── staff API ───────────────────────────────────────────────────────────

    @GetMapping("/api/email-reports/settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> settings(HttpServletRequest request) {
        return staff(request, (cid, uid) -> service.view(cid, uid, access.forRequest(request)));
    }

    @PutMapping("/api/email-reports/settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> save(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return staff(request, (cid, uid) -> {
            service.saveFlags(cid, uid, body);
            return service.view(cid, uid, access.forRequest(request));
        });
    }

    @PostMapping("/api/email-reports/address")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> address(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return staff(request, (cid, uid) -> {
            Object email = body == null ? null : body.get("email");
            String outcome = service.requestAddress(cid, uid, email == null ? null : email.toString(), limiter.clientIp(request));
            Map<String, Object> out = service.view(cid, uid, access.forRequest(request));
            out.put("outcome", outcome);
            return out;
        });
    }

    @PostMapping("/api/email-reports/address/verify")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verify(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return staff(request, (cid, uid) -> {
            Object code = body == null ? null : body.get("code");
            service.verifyAddress(cid, uid, code == null ? null : code.toString());
            return service.view(cid, uid, access.forRequest(request));
        });
    }

    @DeleteMapping("/api/email-reports/address")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> useRegistered(HttpServletRequest request) {
        return staff(request, (cid, uid) -> {
            service.useRegistered(cid, uid);
            return service.view(cid, uid, access.forRequest(request));
        });
    }

    /** "Send me a sample now": only while reports are switched on for the church, and rate-limited per login. */
    @PostMapping("/api/email-reports/sample")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> sample(HttpServletRequest request) {
        return staff(request, (cid, uid) -> {
            if (!service.enabledFor(cid)) throw new Refusal(409, "NOT_ENABLED", "Email reports are not switched on for your church yet.");
            String limited = limiter.check(PublicSendLimiter.EMAIL_REPORT_SAMPLE, (String) null, cid + "#" + uid, cid);
            if (limited != null) throw new Refusal(429, "TOO_MANY", "You asked for several samples just now. Please try again later.");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("message", reports.sample(cid, uid, com.churchgeniuspro.util.AppClock.today()));
            return out;
        });
    }

    // ── Service Admin API ───────────────────────────────────────────────────

    @GetMapping("/api/serviceadmin/email-reports")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminView(HttpServletRequest request) {
        return admin(request, service::adminView);
    }

    @PutMapping("/api/serviceadmin/email-reports/state")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminState(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return admin(request, () -> {
            Object state = body == null ? null : body.get("state");
            service.setState(state == null ? null : state.toString(), actor(request));
            return service.adminView();
        });
    }

    @PutMapping("/api/serviceadmin/email-reports/pilot")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminPilot(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return admin(request, () -> {
            Object cid = body == null ? null : body.get("clientId");
            Object on = body == null ? null : body.get("pilot");
            if (!(on instanceof Boolean b)) throw new Refusal(400, "BAD_VALUE", "Say whether the church is in the pilot.");
            service.setPilot(cid == null ? null : cid.toString(), b, actor(request));
            return service.adminView();
        });
    }

    @PutMapping("/api/serviceadmin/email-reports/options")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminOptions(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return admin(request, () -> {
            if (body != null && body.containsKey("dailyLimit")) service.setDailyLimit(body.get("dailyLimit"), actor(request));
            if (body != null && body.get("weather") instanceof Boolean w) service.setWeather(w, actor(request));
            return service.adminView();
        });
    }

    @PutMapping("/api/serviceadmin/email-reports/exempt")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminExempt(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        return admin(request, () -> {
            Object cid = body == null ? null : body.get("clientId");
            Object on = body == null ? null : body.get("exempt");
            if (!(on instanceof Boolean b)) throw new Refusal(400, "BAD_VALUE", "Say whether the limit applies to the church.");
            service.setExempt(cid == null ? null : cid.toString(), b, actor(request));
            return service.adminView();
        });
    }

    @GetMapping("/api/serviceadmin/email-reports/runs")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> adminRuns(HttpServletRequest request) {
        return admin(request, () -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("runs", reports.recentRuns());
            return out;
        });
    }

    // ── gates ───────────────────────────────────────────────────────────────

    private interface StaffCall { Map<String, Object> run(String clientId, Integer userId); }

    private ResponseEntity<Map<String, Object>> staff(HttpServletRequest request, StaffCall call) {
        HttpSession s = request.getSession(false);
        if (s == null || s.getAttribute("username") == null) return err(401, "NOT_SIGNED_IN", "Please sign in again.");
        if (!EmailReportAccess.isStaffSession(request)) return err(403, "STAFF_ONLY", "Email reports are for staff logins.");
        String cid = (String) s.getAttribute("appClientId");
        Integer uid = (Integer) s.getAttribute("appUserId");
        return run(() -> call.run(cid, uid));
    }

    private ResponseEntity<Map<String, Object>> admin(HttpServletRequest request, Supplier<Map<String, Object>> call) {
        HttpSession s = request.getSession(false);
        if (s == null || !"ServiceAdmin".equals(s.getAttribute("role"))) return err(403, "SERVICE_ADMIN_ONLY", "Service Admin sign-in required.");
        return run(call);
    }

    private static String actor(HttpServletRequest request) {
        Object u = request.getSession(false).getAttribute("serviceAdminUsername");
        return u == null ? "serviceadmin" : u.toString();
    }

    private ResponseEntity<Map<String, Object>> run(Supplier<Map<String, Object>> call) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(call.get());
        } catch (Refusal r) {
            return err(r.status(), r.code(), r.getMessage());
        } catch (RuntimeException e) {
            String ref = UUID.randomUUID().toString().substring(0, 8);
            log.error("Email report settings request failed (ref {})", ref, e);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "Something went wrong. Please try again.");
            body.put("ref", ref);
            return ResponseEntity.status(500).body(body);
        }
    }

    private static ResponseEntity<Map<String, Object>> err(int status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("code", code);
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }
}
