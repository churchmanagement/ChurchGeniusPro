package com.churchgeniuspro.controller;

import com.churchgeniuspro.outreach.OutreachAccess;
import com.churchgeniuspro.outreach.OutreachService;
import com.churchgeniuspro.outreach.OutreachService.DistributionInput;
import com.churchgeniuspro.outreach.OutreachService.OutreachException;
import com.churchgeniuspro.outreach.OutreachService.RepeatException;
import com.churchgeniuspro.util.AppClock;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Outreach &amp; Missions (2026-12-13) — see {@link OutreachService}.
 *
 * <p>The page ({@code /outreach}) and every {@code /api/outreach/**} endpoint are for logins that
 * pass {@link OutreachAccess}; the church is always the session's own, never a parameter.
 */
@Controller
public class OutreachController {

    private final OutreachService service;

    public OutreachController(OutreachService service) { this.service = service; }

    private static ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("error", "Access denied")); }
    private static ResponseEntity<?> bad(String message) { return ResponseEntity.badRequest().body(Map.of("error", message)); }

    private static String text(Map<String, Object> b, String k) { Object v = b == null ? null : b.get(k); return v == null ? null : v.toString(); }

    private static LocalDate date(Object v) {
        try { return v == null || v.toString().isBlank() ? null : LocalDate.parse(v.toString().trim()); }
        catch (Exception e) { throw new OutreachException("That date is not valid."); }
    }

    private static BigDecimal number(Map<String, Object> b, String k, String what) {
        Object v = b == null ? null : b.get(k);
        if (v == null || v.toString().isBlank()) return null;
        try { return new BigDecimal(v.toString().trim().replace(",", "").replace("$", "")); }
        catch (Exception e) { throw new OutreachException(what + " is not a number."); }
    }

    private static Integer whole(Map<String, Object> b, String k, String what) {
        BigDecimal n = number(b, k, what);
        if (n == null) return null;
        try { return n.intValueExact(); }
        catch (Exception e) { throw new OutreachException(what + " must be a whole number."); }
    }

    private static Long id(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        if (v == null || v.toString().isBlank()) return null;
        try { return new BigDecimal(v.toString().trim()).longValueExact(); }
        catch (Exception e) { throw new OutreachException("That entry was not found."); }
    }

    private static Boolean flag(Map<String, Object> b, String k) { Object v = b == null ? null : b.get(k); return v instanceof Boolean x ? x : null; }

    private static String user(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        Object u = s == null ? null : s.getAttribute("username");
        return u == null ? null : u.toString();
    }

    /** Runs one call for the session's church, turning the service's messages into 400 answers. */
    private static ResponseEntity<?> run(HttpServletRequest req, Function<String, Object> call) {
        String cid = OutreachAccess.clientId(req);
        if (cid == null) return denied();
        try {
            Object out = call.apply(cid);
            return ResponseEntity.ok(out == null ? Map.of("success", true) : out);
        } catch (RepeatException e) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("error", e.getMessage()); m.put("repeat", true); m.put("lastOn", e.lastOn.toString());
            return ResponseEntity.status(409).body(m);
        } catch (OutreachException e) {
            return bad(e.getMessage());
        }
    }

    // ---------------------------------------------------------------- page

    @GetMapping("/outreach")
    public String page(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s == null || (s.getAttribute("username") == null && s.getAttribute("memberId") == null)) return RoleGuard.REDIRECT_LOGIN;
        return OutreachAccess.clientId(req) == null ? RoleGuard.FORWARD_ACCESS_DENIED : "forward:/outreach.html";
    }

    /** The lists the page's dropdowns are built from. */
    @ResponseBody
    @GetMapping("/api/outreach/options")
    public ResponseEntity<?> options(HttpServletRequest req) {
        return run(req, cid -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("programTypes", OutreachService.PROGRAM_TYPES); m.put("categories", OutreachService.CATEGORIES);
            m.put("partnerTypes", OutreachService.PARTNER_TYPES); m.put("today", AppClock.today().toString());
            return m;
        });
    }

    // ---------------------------------------------------------------- programs

    @ResponseBody
    @GetMapping("/api/outreach/programs")
    public ResponseEntity<?> programs(HttpServletRequest req) { return run(req, service::programs); }

    /** Body: {@code {id?, name, type, description?, fundName?, repeatDays?, active?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/programs")
    public ResponseEntity<?> saveProgram(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.saveProgram(cid, id(b, "id"), text(b, "name"), text(b, "type"), text(b, "description"),
                text(b, "fundName"), whole(b, "repeatDays", "The waiting period"), flag(b, "active"), user(req)));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/programs/{id}")
    public ResponseEntity<?> removeProgram(@PathVariable Long id, HttpServletRequest req) { return run(req, cid -> service.removeProgram(cid, id)); }

    // ---------------------------------------------------------------- distributions

    @ResponseBody
    @GetMapping("/api/outreach/distributions")
    public ResponseEntity<?> distributions(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                           @RequestParam(required = false) Long programId, HttpServletRequest req) {
        return run(req, cid -> service.distributions(cid, date(from), date(to), programId, AppClock.today()));
    }

    /**
     * Body: {@code {id?, programId, date, category, item?, quantity?, unit?, value?, households?, individuals?,
     * volunteers?, volunteerHours?, reference?, stockItemId?, confirmRepeat?}}. Answers 409 with
     * {@code repeat:true} when the reference label was helped inside the program's waiting period.
     */
    @ResponseBody
    @PostMapping("/api/outreach/distributions")
    public ResponseEntity<?> saveDistribution(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.saveDistribution(cid, id(b, "id"), new DistributionInput(id(b, "programId"), date(b.get("date")),
                text(b, "category"), text(b, "item"), number(b, "quantity", "The quantity"), text(b, "unit"), number(b, "value", "The value"),
                whole(b, "households", "Households served"), whole(b, "individuals", "Individuals served"), whole(b, "volunteers", "Volunteers"),
                number(b, "volunteerHours", "Volunteer hours"), text(b, "reference"), id(b, "stockItemId"), Boolean.TRUE.equals(b.get("confirmRepeat"))),
                user(req), AppClock.today()));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/distributions/{id}")
    public ResponseEntity<?> removeDistribution(@PathVariable Long id, HttpServletRequest req) {
        return run(req, cid -> { service.removeDistribution(cid, id); return null; });
    }

    @ResponseBody
    @GetMapping("/api/outreach/impact")
    public ResponseEntity<?> impact(@RequestParam(required = false) String from, @RequestParam(required = false) String to, HttpServletRequest req) {
        return run(req, cid -> service.impact(cid, date(from), date(to), AppClock.today()));
    }

    // ---------------------------------------------------------------- missions partners

    @ResponseBody
    @GetMapping("/api/outreach/partners")
    public ResponseEntity<?> partners(HttpServletRequest req) { return run(req, cid -> service.partners(cid, AppClock.today())); }

    /** Body: {@code {id?, name, type, region?, monthlyCommitment?, startDate?, note?, active?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/partners")
    public ResponseEntity<?> savePartner(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.savePartner(cid, id(b, "id"), text(b, "name"), text(b, "type"), text(b, "region"),
                number(b, "monthlyCommitment", "The monthly commitment"), date(b.get("startDate")), text(b, "note"), flag(b, "active"), user(req)));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/partners/{id}")
    public ResponseEntity<?> removePartner(@PathVariable Long id, HttpServletRequest req) { return run(req, cid -> service.removePartner(cid, id)); }

    @ResponseBody
    @GetMapping("/api/outreach/support")
    public ResponseEntity<?> support(@RequestParam(required = false) Long partnerId, HttpServletRequest req) {
        return run(req, cid -> service.supportPayments(cid, partnerId));
    }

    /** Body: {@code {partnerId, date, amount, note?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/support")
    public ResponseEntity<?> addSupport(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.addSupport(cid, id(b, "partnerId"), date(b.get("date")), number(b, "amount", "The amount"), text(b, "note"), user(req), AppClock.today()));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/support/{id}")
    public ResponseEntity<?> removeSupport(@PathVariable Long id, HttpServletRequest req) {
        return run(req, cid -> { service.removeSupport(cid, id); return null; });
    }

    // ---------------------------------------------------------------- mission trips

    @ResponseBody
    @GetMapping("/api/outreach/trips")
    public ResponseEntity<?> trips(HttpServletRequest req) { return run(req, service::trips); }

    /** Body: {@code {id?, name, destination?, startDate?, endDate?, goalAmount?, note?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/trips")
    public ResponseEntity<?> saveTrip(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.saveTrip(cid, id(b, "id"), text(b, "name"), text(b, "destination"), date(b.get("startDate")), date(b.get("endDate")),
                number(b, "goalAmount", "The goal"), text(b, "note"), user(req)));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/trips/{id}")
    public ResponseEntity<?> removeTrip(@PathVariable Long id, HttpServletRequest req) {
        return run(req, cid -> { service.removeTrip(cid, id); return null; });
    }

    /** Body: {@code {id?, name, goal?, raised?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/trips/{tripId}/team")
    public ResponseEntity<?> saveParticipant(@PathVariable Long tripId, @RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.saveParticipant(cid, tripId, id(b, "id"), text(b, "name"), number(b, "goal", "The goal"), number(b, "raised", "The amount raised")));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/trips/{tripId}/team/{id}")
    public ResponseEntity<?> removeParticipant(@PathVariable Long tripId, @PathVariable Long id, HttpServletRequest req) {
        return run(req, cid -> { service.removeParticipant(cid, tripId, id); return null; });
    }

    // ---------------------------------------------------------------- pantry stock

    @ResponseBody
    @GetMapping("/api/outreach/stock")
    public ResponseEntity<?> stock(HttpServletRequest req) { return run(req, service::stock); }

    /** Body: {@code {id?, name, unit?, lowLevel?, active?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/stock/items")
    public ResponseEntity<?> saveStockItem(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.saveStockItem(cid, id(b, "id"), text(b, "name"), text(b, "unit"), number(b, "lowLevel", "The running-low level"), flag(b, "active")));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/stock/items/{id}")
    public ResponseEntity<?> removeStockItem(@PathVariable Long id, HttpServletRequest req) { return run(req, cid -> service.removeStockItem(cid, id)); }

    /** Body: {@code {itemId, date, direction: IN|OUT, quantity, source?}}. */
    @ResponseBody
    @PostMapping("/api/outreach/stock/moves")
    public ResponseEntity<?> addStockMove(@RequestBody Map<String, Object> b, HttpServletRequest req) {
        return run(req, cid -> service.addStockMove(cid, id(b, "itemId"), date(b.get("date")), text(b, "direction"), number(b, "quantity", "The quantity"),
                text(b, "source"), user(req), AppClock.today()));
    }

    @ResponseBody
    @DeleteMapping("/api/outreach/stock/moves/{id}")
    public ResponseEntity<?> removeStockMove(@PathVariable Long id, HttpServletRequest req) {
        return run(req, cid -> { service.removeStockMove(cid, id); return null; });
    }
}
