package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.SubscriptionPlan;
import com.churchgeniuspro.repository.SubscriptionPlanRepository;
import com.churchgeniuspro.service.AnnualPricing;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.SubscriptionFeatureCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Service Admin management of subscription plans (create / edit plans, their
 * limits, and feature flags). Guarded by the {@code serviceAdminId} session
 * attribute (same pattern as TestDataController — /api/serviceadmin/* is
 * whitelisted in AuthFilter, so each endpoint checks itself).
 *
 * <h3>Routes</h3>
 * <ul>
 *   <li>{@code GET  /api/serviceadmin/subscription-plans} → all plans + the feature catalog</li>
 *   <li>{@code POST /api/serviceadmin/subscription-plans} → create a plan</li>
 *   <li>{@code PUT  /api/serviceadmin/subscription-plans/{id}} → update a plan</li>
 * </ul>
 */
@RestController
public class SubscriptionPlanAdminController {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SubscriptionPlanRepository planRepo;
    private final SubscriptionService        subscriptionService;

    /**
     * Live churches, for the deactivation guard below. Field-injected and
     * null-checked so this controller's existing construction sites are unchanged.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.churchgeniuspro.repository.ServiceClientRepository clientRepo;

    /** Test seam — supply the client list without a Spring context. */
    public void setClientRepo(com.churchgeniuspro.repository.ServiceClientRepository r) { this.clientRepo = r; }

    /** Refreshed on every plan save so a changed trial duration is live at once. */
    private com.churchgeniuspro.service.TrialPolicy trialPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTrialPolicy(com.churchgeniuspro.service.TrialPolicy p) { this.trialPolicy = p; }

    public SubscriptionPlanAdminController(SubscriptionPlanRepository planRepo,
                                           SubscriptionService subscriptionService) {
        this.planRepo            = planRepo;
        this.subscriptionService = subscriptionService;
    }

    // ── List ──────────────────────────────────────────────────────────────

    @GetMapping("/api/serviceadmin/subscription-plans")
    public ResponseEntity<?> list(HttpServletRequest request) {
        ResponseEntity<?> deny = requireServiceAdmin(request);
        if (deny != null) return deny;

        List<Map<String, Object>> plans = new ArrayList<>();
        for (SubscriptionPlan p : planRepo.findAllByOrderBySortOrderAscIdAsc()) {
            plans.add(toMap(p));
        }
        List<Map<String, Object>> catalog = new ArrayList<>();
        for (SubscriptionFeatureCatalog.Feature f : SubscriptionFeatureCatalog.FEATURES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key",   f.key());
            m.put("label", f.label());
            m.put("group", f.group());
            catalog.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("plans", plans);
        out.put("featureCatalog", catalog);
        out.put("trialDays", trialPolicy != null ? trialPolicy.trialDays()
                                                 : com.churchgeniuspro.service.TrialPolicy.FALLBACK_DAYS);
        return ResponseEntity.ok(out);
    }

    // ── Create ────────────────────────────────────────────────────────────

    @PostMapping("/api/serviceadmin/subscription-plans")
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<?> deny = requireServiceAdmin(request);
        if (deny != null) return deny;

        String code = str(body.get("planCode"));
        String name = str(body.get("planName"));
        if (code == null || name == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "error", "message", "Plan code and plan name are required."));
        }
        code = code.trim().toUpperCase().replaceAll("[^A-Z0-9_]", "_");
        if (planRepo.existsByPlanCodeIgnoreCase(code)) {
            return ResponseEntity.status(409).body(Map.of(
                    "status", "error", "message", "A plan with code '" + code + "' already exists."));
        }

        SubscriptionPlan p = new SubscriptionPlan();
        p.setPlanCode(code);
        try {
            apply(p, body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("status", "error", "message", e.getMessage()));
        }
        p.setPlanName(name);
        p.setFeaturesJson(aiOffByDefault(code, p.getFeaturesJson()));
        planRepo.save(p);
        subscriptionService.clearCache();
        if (trialPolicy != null) trialPolicy.refresh();
        return ResponseEntity.ok(Map.of("status", "success", "plan", toMap(p)));
    }

    // ── Update ────────────────────────────────────────────────────────────

    @PutMapping("/api/serviceadmin/subscription-plans/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                    HttpServletRequest request) {
        ResponseEntity<?> deny = requireServiceAdmin(request);
        if (deny != null) return deny;

        SubscriptionPlan p = planRepo.findById(id).orElse(null);
        if (p == null) {
            return ResponseEntity.status(404).body(Map.of("status", "error", "message", "Plan not found."));
        }
        // Deactivating a plan that clients are ON does not restrict them — it
        // removes the only row that says what their plan allows, and
        // SubscriptionService then falls open: every feature enabled and every
        // numeric limit unlimited, for every client on that plan. Switching off
        // TRIAL, the likeliest one to look disposable, would quietly hand every
        // trial tenant a Pro-shaped account. Refuse, and name the count.
        boolean deactivating = p.isActive()
                && body.containsKey("active") && !Boolean.TRUE.equals(body.get("active"));
        if (deactivating) {
            long onPlan = clientsOnPlan(p.getPlanCode());
            if (onPlan > 0) {
                return ResponseEntity.badRequest().body(Map.of("status", "error", "message",
                        onPlan + " active client" + (onPlan == 1 ? " is" : "s are") + " on the "
                      + p.getPlanName() + " plan. Move them to another plan before deactivating it — "
                      + "a client whose plan cannot be resolved is not restricted, it is unrestricted."));
            }
        }

        try {
            apply(p, body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("status", "error", "message", e.getMessage()));
        }
        if (str(body.get("planName")) != null) p.setPlanName(str(body.get("planName")));
        planRepo.save(p);
        subscriptionService.clearCache();
        if (trialPolicy != null) trialPolicy.refresh();
        return ResponseEntity.ok(Map.of("status", "success", "plan", toMap(p)));
    }

    /** How many live churches resolve to this plan code, by the same mapping the service uses. */
    private long clientsOnPlan(String planCode) {
        if (planCode == null || clientRepo == null) return 0;
        return clientRepo.findAllByDeleteFlagFalseOrderByIdDesc().stream()
                .map(sc -> SubscriptionService.toPlanCode(sc.getSubscriptionType()))
                .filter(planCode::equalsIgnoreCase)
                .count();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /** Copies editable fields from the request body onto the plan. */
    private void apply(SubscriptionPlan p, Map<String, Object> body) {
        if (body.containsKey("description"))             p.setDescription(str(body.get("description")));
        if (body.containsKey("maxPeople"))               p.setMaxPeople(intOrNull(body.get("maxPeople")));
        if (body.containsKey("maxEmailsPerMonth"))       p.setMaxEmailsPerMonth(intOrNull(body.get("maxEmailsPerMonth")));
        if (body.containsKey("maxSmsPerMonth"))          p.setMaxSmsPerMonth(intOrNull(body.get("maxSmsPerMonth")));
        // NOTE: extraSmsCount intentionally NOT handled here — Extra SMS credits
        // are configured per registered client (ServiceClient.extraSmsCount).
        if (body.containsKey("maxOnlineGivingPerMonth")) p.setMaxOnlineGivingPerMonth(intOrNull(body.get("maxOnlineGivingPerMonth")));
        if (body.containsKey("maxMemberPortals"))        p.setMaxMemberPortals(intOrNull(body.get("maxMemberPortals")));
        if (body.containsKey("maxKidsPortals"))          p.setMaxKidsPortals(intOrNull(body.get("maxKidsPortals")));
        if (body.containsKey("maxStaffUsers"))           p.setMaxStaffUsers(intOrNull(body.get("maxStaffUsers")));
        if (body.containsKey("maxBankAccounts"))         p.setMaxBankAccounts(intOrNull(body.get("maxBankAccounts")));
        if (body.containsKey("monthlyPrice"))            p.setMonthlyPrice(priceOrNull(body.get("monthlyPrice")));
        if (body.containsKey("yearlyPrice"))             p.setYearlyPrice(priceOrNull(body.get("yearlyPrice")));   // blank = not offered yearly
        applyAnnual(p, body);
        if (body.containsKey("trialDays")) {
            Integer d = intOrNull(body.get("trialDays"));
            // Only the bounds are enforced; null clears it (TrialPolicy then falls back).
            p.setTrialDays(d == null ? null : Math.max(com.churchgeniuspro.service.TrialPolicy.MIN_DAYS,
                                                       Math.min(com.churchgeniuspro.service.TrialPolicy.MAX_DAYS, d)));
        }
        if (body.containsKey("sortOrder"))               p.setSortOrder(intOrNull(body.get("sortOrder")));
        if (body.containsKey("active"))                  p.setActive(Boolean.TRUE.equals(body.get("active"))
                                                                  || "true".equalsIgnoreCase(str(body.get("active"))));
        Object features = body.get("features");
        if (features instanceof Map<?, ?> m) {
            try { p.setFeaturesJson(MAPPER.writeValueAsString(m)); } catch (Exception ignored) { }
        }
    }

    /**
     * Annual billing settings (2026-12-07). Only touched when the request names
     * {@code annualEnabled}, so a caller that still sends just {@code yearlyPrice}
     * leaves a legacy plan exactly as it was. Invalid settings are refused here —
     * the browser's own checks are a convenience, not the rule.
     *
     * @throws IllegalArgumentException with the message to show
     */
    private void applyAnnual(SubscriptionPlan p, Map<String, Object> body) {
        if (!body.containsKey("annualEnabled")) {
            // Nothing about annual billing was sent, but a changed monthly price can still
            // make the stored annual discount impossible (e.g. $ off ≥ the new annual price).
            String stale = AnnualPricing.problem(p);
            if (stale != null) throw new IllegalArgumentException(stale);
            return;
        }
        Object raw = body.get("annualEnabled");
        boolean on = Boolean.TRUE.equals(raw) || "true".equalsIgnoreCase(str(raw));
        p.setAnnualEnabled(on);
        if (body.containsKey("annualDiscountType")) {
            String t = str(body.get("annualDiscountType"));
            p.setAnnualDiscountType(t == null ? AnnualPricing.NONE : t.toUpperCase());
        }
        if (body.containsKey("annualDiscountValue")) p.setAnnualDiscountValue(priceOrNull(body.get("annualDiscountValue")));
        if (body.containsKey("annualDiscountStart")) p.setAnnualDiscountStart(dateOrNull(body.get("annualDiscountStart"), "start date"));
        if (body.containsKey("annualDiscountEnd"))   p.setAnnualDiscountEnd(dateOrNull(body.get("annualDiscountEnd"), "end date"));
        if (!on) return;
        if (p.getAnnualDiscountType() == null) p.setAnnualDiscountType(AnnualPricing.NONE);
        if (AnnualPricing.NONE.equals(p.getAnnualDiscountType())) {
            p.setAnnualDiscountValue(null);
            p.setAnnualDiscountStart(null);
            p.setAnnualDiscountEnd(null);
        }
        String problem = AnnualPricing.problem(p);
        if (problem != null) throw new IllegalArgumentException(problem);
        // yearly_price keeps meaning "a fixed annual price" and nothing else.
        p.setYearlyPrice(AnnualPricing.FIXED_PRICE.equals(p.getAnnualDiscountType()) ? p.getAnnualDiscountValue() : null);
    }

    private static java.time.LocalDate dateOrNull(Object o, String what) {
        String s = str(o);
        if (s == null) return null;
        try {
            return java.time.LocalDate.parse(s);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Enter the annual discount's " + what + " as a valid date.");
        }
    }

    /**
     * AI features are PRO / TRIAL only by default (2026-11-05): a plan created with any other code gets every
     * AI-group key set to {@code false} unless the request named it {@code true} — a missing key would otherwise
     * mean "enabled". Only on CREATE; editing an existing plan stores exactly what the Service Admin ticked.
     */
    static String aiOffByDefault(String planCode, String featuresJson) {
        String code = planCode == null ? "" : planCode.trim().toUpperCase();
        if (SubscriptionFeatureCatalog.AI_DEFAULT_ON_PLANS.contains(code)) return featuresJson;
        try {
            Map<String, Object> m = featuresJson == null || featuresJson.isBlank() ? new LinkedHashMap<>()
                    : MAPPER.readValue(featuresJson, new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {});
            for (String key : SubscriptionFeatureCatalog.aiFeatureKeys()) m.putIfAbsent(key, Boolean.FALSE);
            return MAPPER.writeValueAsString(m);
        } catch (Exception e) {
            return featuresJson;   // not a JSON object we understand — leave it as the editor sent it
        }
    }

    private Map<String, Object> toMap(SubscriptionPlan p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id",                      p.getId());
        m.put("planCode",                p.getPlanCode());
        m.put("planName",                p.getPlanName());
        m.put("description",             p.getDescription());
        m.put("maxPeople",               p.getMaxPeople());
        m.put("maxEmailsPerMonth",       p.getMaxEmailsPerMonth());
        m.put("maxSmsPerMonth",          p.getMaxSmsPerMonth());
        m.put("maxOnlineGivingPerMonth", p.getMaxOnlineGivingPerMonth());
        m.put("maxMemberPortals",        p.getMaxMemberPortals());
        m.put("maxKidsPortals",          p.getMaxKidsPortals());
        m.put("maxStaffUsers",           p.getMaxStaffUsers());
        m.put("maxBankAccounts",         p.getMaxBankAccounts());
        m.put("monthlyPrice",            p.getMonthlyPrice() != null ? p.getMonthlyPrice() : java.math.BigDecimal.ZERO);
        // yearlyPrice = today's annual list price (null = no annual option), from the one calculation.
        AnnualPricing.Quote annual = AnnualPricing.quote(p);
        m.put("yearlyPrice",             annual == null ? null : annual.finalAnnual());
        m.put("annual",                  annual == null ? null : annual.toMap());
        // The settings as stored, for the plan editor. A legacy plan (annualEnabled null) with a
        // yearly price is presented as "on, fixed annual price" — which is what it has always been.
        boolean legacyOn = p.getAnnualEnabled() == null && p.getYearlyPrice() != null;
        m.put("annualEnabled",           Boolean.TRUE.equals(p.getAnnualEnabled()) || legacyOn);
        m.put("annualLegacy",            p.getAnnualEnabled() == null);
        m.put("annualDiscountType",      legacyOn ? AnnualPricing.FIXED_PRICE
                                         : (p.getAnnualDiscountType() == null ? AnnualPricing.NONE : p.getAnnualDiscountType()));
        m.put("annualDiscountValue",     legacyOn ? p.getYearlyPrice() : p.getAnnualDiscountValue());
        m.put("annualDiscountStart",     p.getAnnualDiscountStart() == null ? null : p.getAnnualDiscountStart().toString());
        m.put("annualDiscountEnd",       p.getAnnualDiscountEnd() == null ? null : p.getAnnualDiscountEnd().toString());
        m.put("regularAnnual",           AnnualPricing.regularAnnual(p));
        m.put("trialDays",               p.getTrialDays());
        // The "N-day free trial · " prefix is rendered, never stored, so it always
        // follows the configured duration (configured on this plan, else the policy).
        boolean isTrial = com.churchgeniuspro.service.TrialPolicy.TRIAL_PLAN_CODE.equalsIgnoreCase(p.getPlanCode());
        int shownDays = trialPolicy != null ? trialPolicy.resolve(p.getTrialDays())
                : (com.churchgeniuspro.service.TrialPolicy.inRange(p.getTrialDays()) ? p.getTrialDays()
                                                                                       : com.churchgeniuspro.service.TrialPolicy.FALLBACK_DAYS);
        m.put("displayDescription", isTrial
                ? shownDays + "-day free trial"
                  + (p.getDescription() != null && !p.getDescription().isBlank() ? " · " + p.getDescription() : "")
                : p.getDescription());
        m.put("active",                  p.isActive());
        m.put("sortOrder",               p.getSortOrder());
        try {
            m.put("features", p.getFeaturesJson() != null && !p.getFeaturesJson().isBlank()
                    ? MAPPER.readValue(p.getFeaturesJson(), Map.class) : Map.of());
        } catch (Exception e) {
            m.put("features", Map.of());
        }
        return m;
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    /** Blank/"unlimited"/null → null (unlimited); otherwise the integer. */
    /** "14.99", 14.99, "" → BigDecimal or null; negative or unparsable → null. */
    private static java.math.BigDecimal priceOrNull(Object v) {
        if (v == null) return null;
        String t = v.toString().trim().replace("$", "").replace(",", "");
        if (t.isEmpty()) return null;
        try {
            java.math.BigDecimal d = new java.math.BigDecimal(t).setScale(2, java.math.RoundingMode.HALF_UP);
            return d.signum() < 0 ? null : d;
        } catch (NumberFormatException e) { return null; }
    }

    private static Integer intOrNull(Object o) {
        String s = str(o);
        if (s == null || s.equalsIgnoreCase("unlimited")) return null;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return null; }
    }

    /** Same service-admin session guard pattern as TestDataController. */
    private ResponseEntity<?> requireServiceAdmin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute("serviceAdminId") == null) {
            return ResponseEntity.status(401).body(Map.of(
                    "status", "error", "message", "Service admin login required."));
        }
        return null;
    }
}
