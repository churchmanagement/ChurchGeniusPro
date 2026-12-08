package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.ChurchRegistration;
import com.churchgeniuspro.hibernate.WorshipChart;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.worship.WorshipChartService;
import com.churchgeniuspro.worship.WorshipChartService.ChartException;
import com.churchgeniuspro.worship.WorshipChartService.Usage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chord charts, CCLI details and the song usage report (2026-12-08) — page {@code /worshipCharts}
 * and API under {@code /api/worship/charts}.
 *
 * <p><b>Who.</b> One rule for the page and every endpoint: the guard chain of the
 * {@code /worshipPlanning} page — a staff Admin/User/SuperAdmin login or a Member Portal login,
 * with the {@code general.ministry.worship} permission and, for a Member Portal login, the
 * {@code member.worship} permission as well. So whoever can open Worship Planning can see and
 * edit charts, and nobody else. (Worship team members are stored as names, not as logins, so
 * access cannot be narrowed to "the songs on my own set list".)
 *
 * <p>The API sits under {@code /api/worship}, which the plan's Worship feature and the Member
 * Portal scope filter already cover.
 */
@Controller
public class WorshipChartController {

    private final WorshipChartService service;
    private final ChurchRegistrationRepository churches;

    public WorshipChartController(WorshipChartService service, ChurchRegistrationRepository churches) {
        this.service = service;
        this.churches = churches;
    }

    /** The {@code /worshipPlanning} chain. Null when allowed, else the RoleGuard outcome. */
    static String deny(HttpServletRequest request) {
        String deny = RoleGuard.requireAdminOrUser(request);
        if (deny == null) deny = RoleGuard.requirePagePermission(request, "general.ministry.worship");
        if (deny == null) deny = RoleGuard.requireMemberPermission(request, "member.worship");
        return deny;
    }

    @GetMapping("/worshipCharts")
    public String page(HttpServletRequest request) {
        String deny = deny(request);
        return deny != null ? deny : "forward:/worship-charts.html";
    }

    /** The church id, or the error response to send. */
    private static Object gate(HttpServletRequest request) {
        String deny = deny(request);
        if (deny != null) return ResponseEntity.status(RoleGuard.REDIRECT_LOGIN.equals(deny) ? 401 : 403).body(Map.of("error", "Access denied"));
        String clientId = RoleGuard.clientId(request);
        return clientId != null ? clientId : ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
    }

    private static ResponseEntity<?> bad(String message) { return ResponseEntity.badRequest().body(Map.of("error", message)); }

    private static String who(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null) return null;
        Object u = s.getAttribute("username");
        return u != null ? u.toString() : (s.getAttribute("memberId") != null ? "member:" + s.getAttribute("memberId") : null);
    }

    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : v.toString();
    }

    @ResponseBody
    @GetMapping("/api/worship/charts")
    public ResponseEntity<?> library(HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        return ResponseEntity.ok(service.library((String) g, AppClock.today()));
    }

    @ResponseBody
    @GetMapping("/api/worship/charts/{id}")
    public ResponseEntity<?> one(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        try { return ResponseEntity.ok(WorshipChartService.view(service.get((String) g, id), true)); }
        catch (ChartException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }

    /** The chart for a set-list title; {@code {found:false}} when there is none. */
    @ResponseBody
    @GetMapping("/api/worship/charts/by-title")
    public ResponseEntity<?> byTitle(@RequestParam String title, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        WorshipChart c = service.byTitle((String) g, title);
        if (c == null) return ResponseEntity.ok(Map.of("found", false));
        Map<String, Object> m = WorshipChartService.view(c, true);
        m.put("found", true);
        return ResponseEntity.ok(m);
    }

    /** Body: {@code {id?, title, ccliNumber?, author?, copyright?, defaultKey?, chart?}}. */
    @ResponseBody
    @PostMapping("/api/worship/charts")
    public ResponseEntity<?> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        try {
            Long id = body.get("id") instanceof Number n ? Long.valueOf(n.longValue()) : null;
            WorshipChart c = service.save((String) g, id, text(body, "title"), text(body, "ccliNumber"), text(body, "author"),
                    text(body, "copyright"), text(body, "defaultKey"), text(body, "chart"), who(request));
            return ResponseEntity.ok(WorshipChartService.view(c, true));
        } catch (ChartException e) { return bad(e.getMessage()); }
    }

    @ResponseBody
    @DeleteMapping("/api/worship/charts/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        try { service.delete((String) g, id); return ResponseEntity.ok(Map.of("success", true)); }
        catch (ChartException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }

    @ResponseBody
    @GetMapping("/api/worship/charts/usage")
    public ResponseEntity<?> usage(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        try {
            List<Usage> rows = service.usage((String) g, from, to);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", from.toString()); out.put("to", to.toString());
            out.put("songs", rows.stream().map(WorshipChartService::view).toList());
            out.put("withoutCcli", rows.stream().filter(u -> u.ccliNumber() == null).count());
            return ResponseEntity.ok(out);
        } catch (ChartException e) { return bad(e.getMessage()); }
    }

    @ResponseBody
    @GetMapping("/api/worship/charts/usage.xlsx")
    public ResponseEntity<?> usageXlsx(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                       HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        try {
            List<Usage> rows = service.usage((String) g, from, to);
            String church = churches.findByClientIdAndDeleteFlagFalse((String) g).map(ChurchRegistration::getChurchName).orElse("");
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"song-usage_" + from + "_to_" + to + ".xlsx\"")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(WorshipChartService.usageWorkbook(church, from, to, rows));
        } catch (ChartException e) { return bad(e.getMessage()); }
    }
}
