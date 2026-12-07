package com.churchgeniuspro.subscription;

import com.churchgeniuspro.controller.SubscriptionPlanAdminController;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.hibernate.SubscriptionPlan;
import com.churchgeniuspro.repository.SubscriptionPlanRepository;
import com.churchgeniuspro.service.AnnualPricing;
import com.churchgeniuspro.service.SubscriptionLifecycleService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.AppClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Annual billing with a configurable per-plan discount (2026-12-07): the one price
 * calculation, the promotional window, legacy plans left alone, the Service Admin
 * API's validation, and the no-stacking rule's arithmetic.
 */
@DisplayName("Annual billing — the price calculation and its configuration")
class AnnualPricingTest {

    private final LocalDate today = AppClock.today();

    private static SubscriptionPlan plan(String monthly, String yearly) {
        SubscriptionPlan p = new SubscriptionPlan();
        p.setId(7L);
        p.setPlanCode("STANDARD");
        p.setPlanName("Standard");
        p.setActive(true);
        p.setMonthlyPrice(monthly == null ? null : new BigDecimal(monthly));
        p.setYearlyPrice(yearly == null ? null : new BigDecimal(yearly));
        return p;
    }

    private static SubscriptionPlan annual(String monthly, String type, String value) {
        SubscriptionPlan p = plan(monthly, null);
        p.setAnnualEnabled(true);
        p.setAnnualDiscountType(type);
        p.setAnnualDiscountValue(value == null ? null : new BigDecimal(value));
        return p;
    }

    private static void money(BigDecimal actual, String expected) {
        assertThat(actual).isEqualByComparingTo(expected);
    }

    // ── the calculation ────────────────────────────────────────────────────

    @Test @DisplayName("percent off: regular annual = 12 × monthly, then the discount, final price and monthly equivalent")
    void percent() {
        AnnualPricing.Quote q = AnnualPricing.quote(annual("20.00", "PERCENT", "20"), today);
        money(q.regularMonthly(), "20.00");
        money(q.regularAnnual(), "240.00");
        money(q.discount(), "48.00");
        money(q.finalAnnual(), "192.00");
        money(q.monthlyEquivalent(), "16.00");
        money(q.percentSaved(), "20");
        assertThat(q.discountActive()).isTrue();
        // Rounds to the cent, half up: 12 × 14.99 = 179.88, less 15% = 152.898 → 152.90.
        money(AnnualPricing.price(annual("14.99", "PERCENT", "15"), today), "152.90");
    }

    @Test @DisplayName("amount off, fixed annual price and no discount")
    void otherTypes() {
        AnnualPricing.Quote off = AnnualPricing.quote(annual("40.00", "AMOUNT_OFF", "80"), today);
        money(off.regularAnnual(), "480.00");
        money(off.finalAnnual(), "400.00");
        money(off.discount(), "80.00");
        money(off.monthlyEquivalent(), "33.33");

        AnnualPricing.Quote fixed = AnnualPricing.quote(annual("40.00", "FIXED_PRICE", "399"), today);
        money(fixed.finalAnnual(), "399.00");
        money(fixed.discount(), "81.00");

        AnnualPricing.Quote none = AnnualPricing.quote(annual("40.00", "NONE", null), today);
        money(none.finalAnnual(), "480.00");
        money(none.discount(), "0.00");
        assertThat(none.discountActive()).isFalse();
    }

    @Test @DisplayName("promotional dates: the discount applies only inside the window (both ends inclusive)")
    void window() {
        SubscriptionPlan p = annual("20.00", "PERCENT", "25");
        p.setAnnualDiscountStart(today.plusDays(2));
        p.setAnnualDiscountEnd(today.plusDays(10));
        money(AnnualPricing.price(p, today), "240.00");                 // not started: regular annual, still offered
        money(AnnualPricing.price(p, today.plusDays(2)), "180.00");
        money(AnnualPricing.price(p, today.plusDays(10)), "180.00");
        money(AnnualPricing.price(p, today.plusDays(11)), "240.00");    // ended
        assertThat(AnnualPricing.quote(p, today).discountActive()).isFalse();
        p.setAnnualDiscountStart(null);                                  // open-ended start
        money(AnnualPricing.price(p, today), "180.00");
    }

    @Test @DisplayName("a misconfigured discount never raises the price, never makes it free")
    void neverWorse() {
        money(AnnualPricing.price(annual("20.00", "FIXED_PRICE", "999"), today), "240.00");
        money(AnnualPricing.price(annual("20.00", "AMOUNT_OFF", "240"), today), "240.00");
        money(AnnualPricing.price(annual("20.00", "PERCENT", "100"), today), "240.00");
        money(AnnualPricing.price(annual("20.00", "SOMETHING", "5"), today), "240.00");
        assertThat(AnnualPricing.price(annual("0", "PERCENT", "10"), today)).isNull();   // nothing to charge annually
    }

    @Test @DisplayName("existing plans are untouched: null settings mean the stored yearly price, or monthly only")
    void legacy() {
        SubscriptionPlan withYearly = plan("14.99", "149.00");
        assertThat(withYearly.getAnnualEnabled()).isNull();
        money(SubscriptionLifecycleService.listPrice(withYearly, "YEARLY"), "149.00");
        money(SubscriptionLifecycleService.listPrice(withYearly, "MONTHLY"), "14.99");
        AnnualPricing.Quote q = AnnualPricing.quote(withYearly, today);
        money(q.regularAnnual(), "179.88");
        money(q.discount(), "30.88");

        SubscriptionPlan monthlyOnly = plan("34.99", null);
        assertThat(SubscriptionLifecycleService.listPrice(monthlyOnly, "YEARLY")).isNull();
        assertThat(AnnualPricing.offered(monthlyOnly)).isFalse();

        SubscriptionPlan off = plan("14.99", "149.00");
        off.setAnnualEnabled(false);
        assertThat(AnnualPricing.offered(off)).isFalse();
        money(SubscriptionLifecycleService.listPrice(off, "MONTHLY"), "14.99");          // monthly is always available
    }

    @Test @DisplayName("the list price for YEARLY is the annual price, so assignment, conversion and invoices all agree")
    void listPriceIsTheOnePrice() {
        SubscriptionPlan p = annual("20.00", "PERCENT", "20");
        money(SubscriptionLifecycleService.listPrice(p, "YEARLY"), "192.00");
        money(SubscriptionLifecycleService.listPrice(p, "MONTHLY"), "20.00");
    }

    // ── no stacking: the arithmetic ────────────────────────────────────────

    @Test @DisplayName("no stacking: the better of the promotion (from the regular annual price) and the annual price")
    void bestPrice() {
        SubscriptionPlan p = annual("20.00", "PERCENT", "20");           // annual price 192, regular annual 240
        BigDecimal regular = new BigDecimal("192.00");
        money(AnnualPricing.bestPrice("PERCENT", new BigDecimal("50"), regular, p, "YEARLY", false), "120.00");   // not 96
        money(AnnualPricing.bestPrice("PERCENT", new BigDecimal("10"), regular, p, "YEARLY", false), "192.00");   // 216 loses
        money(AnnualPricing.bestPrice("FIXED_PRICE", new BigDecimal("150"), regular, p, "YEARLY", false), "150.00");
        // Monthly customers, negotiated prices and legacy plans: exactly the promotion on their own price.
        money(AnnualPricing.bestPrice("PERCENT", new BigDecimal("50"), new BigDecimal("20.00"), p, "MONTHLY", false), "10.00");
        money(AnnualPricing.bestPrice("PERCENT", new BigDecimal("50"), new BigDecimal("150.00"), p, "YEARLY", true), "75.00");
        money(AnnualPricing.bestPrice("PERCENT", new BigDecimal("50"), new BigDecimal("149.00"), plan("14.99", "149.00"), "YEARLY", false), "74.50");
    }

    // ── existing customers ─────────────────────────────────────────────────

    @Test @DisplayName("changing a plan's annual discount never changes what an existing client pays")
    void existingClientsKeepTheirPrice() {
        SubscriptionPlan p = annual("20.00", "PERCENT", "20");
        SubscriptionPlanRepository plans = mock(SubscriptionPlanRepository.class);
        when(plans.findByPlanCodeIgnoreCase(any())).thenReturn(Optional.of(p));
        SubscriptionLifecycleService lifecycle = new SubscriptionLifecycleService(plans,
                mock(com.churchgeniuspro.repository.SubscriptionChangeRepository.class));
        ServiceClient c = new ServiceClient();
        c.setSubscriptionType("STANDARD");
        c.setBillingFrequency("YEARLY");
        c.setSubscriptionPrice(new BigDecimal("192.00"));               // copied when the plan was assigned
        c.setPriceOverridden(false);
        SubscriptionLifecycleService.Snapshot before = SubscriptionLifecycleService.snapshot(c);
        p.setAnnualDiscountValue(new BigDecimal("50"));                  // the admin changes the discount
        lifecycle.applyPricing(c, before, "YEARLY", null, null, false);  // an unrelated edit of the client
        money(c.getSubscriptionPrice(), "192.00");
        money(SubscriptionLifecycleService.listPrice(p, "YEARLY"), "120.00");   // new subscriptions get the new price
    }

    // ── Service Admin API ──────────────────────────────────────────────────

    private SubscriptionPlanRepository repo;

    private SubscriptionPlanAdminController controller(SubscriptionPlan p) {
        repo = mock(SubscriptionPlanRepository.class);
        when(repo.findById(7L)).thenReturn(Optional.of(p));
        when(repo.save(any(SubscriptionPlan.class))).thenAnswer(i -> i.getArgument(0));
        return new SubscriptionPlanAdminController(repo, mock(SubscriptionService.class));
    }

    private static MockHttpServletRequest admin() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.getSession(true).setAttribute("serviceAdminId", 1);
        req.getSession().setAttribute("role", "ServiceAdmin");
        return req;
    }

    private static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test @DisplayName("admin API: saves the annual settings and returns the calculated breakdown")
    @SuppressWarnings("unchecked")
    void adminSaves() {
        SubscriptionPlan p = plan("20.00", null);
        ResponseEntity<?> r = controller(p).update(7L, body("annualEnabled", true, "annualDiscountType", "percent",
                "annualDiscountValue", "20", "annualDiscountStart", today.toString(), "annualDiscountEnd", today.plusDays(30).toString()), admin());
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(p.getAnnualEnabled()).isTrue();
        assertThat(p.getAnnualDiscountType()).isEqualTo("PERCENT");
        assertThat(p.getAnnualDiscountEnd()).isEqualTo(today.plusDays(30));
        assertThat(p.getYearlyPrice()).isNull();
        Map<String, Object> out = (Map<String, Object>) ((Map<String, Object>) r.getBody()).get("plan");
        assertThat(out.get("yearlyPrice")).isEqualTo(new BigDecimal("192.00"));
        assertThat(((Map<String, Object>) out.get("annual")).get("monthlyEquivalent")).isEqualTo(new BigDecimal("16.00"));
        assertThat(out.get("annualEnabled")).isEqualTo(true);

        // A fixed annual price is kept in yearly_price too, which has always meant exactly that.
        controller(p).update(7L, body("annualEnabled", true, "annualDiscountType", "FIXED_PRICE", "annualDiscountValue", "199"), admin());
        money(p.getYearlyPrice(), "199.00");
        money(SubscriptionLifecycleService.listPrice(p, "YEARLY"), "199.00");

        // Switching it off stops new annual subscriptions; monthly is untouched.
        controller(p).update(7L, body("annualEnabled", false), admin());
        assertThat(SubscriptionLifecycleService.listPrice(p, "YEARLY")).isNull();
        money(SubscriptionLifecycleService.listPrice(p, "MONTHLY"), "20.00");
    }

    @Test @DisplayName("admin API: impossible settings are refused by the server and nothing is saved")
    void adminValidates() {
        Object[][] bad = {
                {"PERCENT", "100", "less than 100%"},
                {"PERCENT", "", "discount value"},
                {"AMOUNT_OFF", "240", "less than the regular annual price"},
                {"FIXED_PRICE", "300", "cannot be more than the regular annual price"},
                {"FIXED_PRICE", "0", "fixed annual price"},
                {"BOGUS", "5", "discount type"},
        };
        for (Object[] b : bad) {
            SubscriptionPlan p = plan("20.00", null);
            ResponseEntity<?> r = controller(p).update(7L, body("annualEnabled", true, "annualDiscountType", b[0], "annualDiscountValue", b[1]), admin());
            assertThat(r.getStatusCode().value()).as("%s %s", b[0], b[1]).isEqualTo(400);
            assertThat(String.valueOf(((Map<?, ?>) r.getBody()).get("message"))).contains((String) b[2]);
            verify(repo, never()).save(any());
        }
        SubscriptionPlan p = plan("20.00", null);
        ResponseEntity<?> r = controller(p).update(7L, body("annualEnabled", true, "annualDiscountType", "PERCENT", "annualDiscountValue", "10",
                "annualDiscountStart", today.plusDays(5).toString(), "annualDiscountEnd", today.toString()), admin());
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(String.valueOf(((Map<?, ?>) r.getBody()).get("message"))).contains("end date");

        SubscriptionPlan free = plan("0", null);
        r = controller(free).update(7L, body("annualEnabled", true, "annualDiscountType", "NONE"), admin());
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(String.valueOf(((Map<?, ?>) r.getBody()).get("message"))).contains("monthly price");
    }

    @Test @DisplayName("admin API: a request that says nothing about annual billing leaves a legacy plan as it was")
    @SuppressWarnings("unchecked")
    void adminLegacyUntouched() {
        SubscriptionPlan p = plan("14.99", "149.00");
        ResponseEntity<?> r = controller(p).update(7L, body("description", "Updated"), admin());
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(p.getAnnualEnabled()).isNull();
        money(p.getYearlyPrice(), "149.00");
        Map<String, Object> out = (Map<String, Object>) ((Map<String, Object>) r.getBody()).get("plan");
        // The editor is shown what the plan has always been: on, at a fixed annual price.
        assertThat(out.get("annualEnabled")).isEqualTo(true);
        assertThat(out.get("annualDiscountType")).isEqualTo("FIXED_PRICE");
        assertThat(out.get("annualLegacy")).isEqualTo(true);
    }

    // ── the pages and the migration ────────────────────────────────────────

    @Test @DisplayName("the request page shows the server's figures and sends only the plan and frequency")
    void requestPage() throws Exception {
        String html = Files.readString(Paths.get("src/main/resources/static/subscriptionReq.html"));
        assertThat(html).contains("Regular monthly price", "Regular annual price", "Annual discount", "Annual price", "Monthly equivalent");
        assertThat(html).contains("p.annual");
        // The submit payload carries no price of any kind.
        String payload = html.substring(html.indexOf("var payload = {"), html.indexOf("};", html.indexOf("var payload = {")));
        assertThat(payload).contains("planCode", "billingFrequency").doesNotContainIgnoringCase("price").doesNotContain("annual");
    }

    @Test @DisplayName("the new columns are mirrored in the production migration and are all nullable")
    void migration() throws Exception {
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        for (String col : new String[]{"annual_enabled", "annual_discount_type", "annual_discount_value",
                "annual_discount_start", "annual_discount_end"}) {
            assertThat(sql).contains("ALTER TABLE subscription_plan ADD COLUMN IF NOT EXISTS " + col);
        }
        String added = sql.substring(sql.indexOf("ADD COLUMN IF NOT EXISTS annual_enabled"));
        int next = added.indexOf("-- ────");                        // later sections belong to later phases
        if (next > 0) added = added.substring(0, next);
        assertThat(added).doesNotContain("NOT NULL").doesNotContain("UPDATE ");
    }
}
