package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.ChurchRegistration;
import com.churchgeniuspro.reportbuilder.ReportBuilderExcelWriter;
import com.churchgeniuspro.reportbuilder.ReportBuilderService;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Kind;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Line;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Report;
import com.churchgeniuspro.reportbuilder.ReportPeriods;
import com.churchgeniuspro.reportbuilder.ReportPeriods.Range;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Report Builder (2026-12-08): page {@code /report-builder} and its read-only API under
 * {@code /api/reports/builder}.
 *
 * <p>Access is the Accounting Reports rule, unchanged: Accountant/Admin roles
 * ({@code requireAccountantOrAdmin}) and the {@code accounting.reports} permission — the page
 * route checks both, and the API sits under {@code /api/reports}, which
 * {@code PermissionApiCatalog} and the plan's Accounting feature already guard. The attendance
 * report is offered only to a login that may also open Attendance ({@link AiAccessPolicy}).
 */
@Controller
public class ReportBuilderController {

    private final ReportBuilderService service;
    private final ChurchRegistrationRepository churches;
    private final AiAccessPolicy policy;

    public ReportBuilderController(ReportBuilderService service, ChurchRegistrationRepository churches, AiAccessPolicy policy) {
        this.service = service;
        this.churches = churches;
        this.policy = policy;
    }

    @GetMapping("/report-builder")
    public String page(HttpServletRequest request) {
        String deny = RoleGuard.requireAccountantOrAdmin(request);
        if (deny != null) return deny;
        deny = RoleGuard.requirePagePermission(request, "accounting.reports");
        if (deny != null) return deny;
        return "forward:/report-builder.html";
    }

    /** The church id, or a ready error response. */
    private static Object gate(HttpServletRequest request) {
        if (RoleGuard.requireAccountantOrAdmin(request) != null) return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        return clientId;
    }

    boolean allowed(Kind kind, HttpServletRequest request, String clientId) {
        if (kind.finance) return true;                           // the gate and the path rule already cover it
        AiAccessPolicy.CrossAccess x = policy.crossAccess(request, clientId);
        return x != null && x.attendance();
    }

    /** The reports this login may run. */
    @ResponseBody
    @GetMapping("/api/reports/builder/options")
    public ResponseEntity<?> options(HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Kind k : Kind.values()) {
            if (!allowed(k, request, (String) g)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", k.key); m.put("title", k.title); m.put("money", k.money);
            out.add(m);
        }
        return ResponseEntity.ok(Map.of("reports", out, "today", AppClock.today().toString()));
    }

    /** Builds the report, or returns the error response to send. */
    private Object build(String clientId, String report, String period, LocalDate from, LocalDate to, String compare, HttpServletRequest request) {
        try {
            Kind kind = Kind.of(report);
            if (!allowed(kind, request, clientId)) return ResponseEntity.status(403).body(Map.of("error", "You do not have access to that report."));
            Range range = ReportPeriods.resolve(period, from, to, AppClock.today());
            return service.build(clientId, kind, range, ReportPeriods.compare(compare, range));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @ResponseBody
    @GetMapping("/api/reports/builder")
    public ResponseEntity<?> run(@RequestParam String report,
                                 @RequestParam(required = false) String period,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(required = false) String compare,
                                 HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        Object built = build((String) g, report, period, from, to, compare, request);
        if (built instanceof ResponseEntity<?> r) return r;
        return ResponseEntity.ok(json((Report) built));
    }

    @ResponseBody
    @GetMapping("/api/reports/builder/xlsx")
    public ResponseEntity<?> xlsx(@RequestParam String report,
                                  @RequestParam(required = false) String period,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                  @RequestParam(required = false) String compare,
                                  HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        Object built = build((String) g, report, period, from, to, compare, request);
        if (built instanceof ResponseEntity<?> r) return r;
        Report rep = (Report) built;
        String church = churches.findByClientIdAndDeleteFlagFalse((String) g).map(ChurchRegistration::getChurchName).orElse("");
        String file = rep.kind().key.replace('_', '-') + "_" + rep.period().from() + "_to_" + rep.period().to() + ".xlsx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(ReportBuilderExcelWriter.write(church, rep));
    }

    static Map<String, Object> json(Report rep) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("report", rep.kind().key);
        out.put("title", rep.kind().title);
        out.put("money", rep.kind().money);
        out.put("period", range(rep.period()));
        out.put("compare", rep.compare() == null ? null : range(rep.compare()));
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Line l : rep.lines()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", l.level()); m.put("label", l.label()); m.put("current", l.current());
            if (rep.compare() != null) { m.put("previous", l.previous()); m.put("change", l.change()); m.put("percent", l.percent()); }
            lines.add(m);
        }
        out.put("lines", lines);
        return out;
    }

    private static Map<String, Object> range(Range r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", r.from().toString()); m.put("to", r.to().toString()); m.put("label", r.label());
        return m;
    }
}
