package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.SubscriptionPlan;
import com.churchgeniuspro.util.AppClock;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one place that works out a plan's ANNUAL price (2026-12-07).
 *
 * <p>Everything that shows or charges an annual price — the Subscription Request
 * form, the request's invoice, Convert, the Service Admin screens — goes through
 * {@link SubscriptionLifecycleService#listPrice}, which delegates here, so the
 * browser is never trusted with a price and no two screens can disagree.
 *
 * <h3>Rules</h3>
 * <ul>
 *   <li><b>Legacy plan</b> ({@code annualEnabled == null}): offered yearly only when
 *       {@code yearlyPrice} is set, at exactly that price — the behaviour before
 *       this feature, untouched.</li>
 *   <li><b>Switched off</b> ({@code FALSE}): not offered yearly.</li>
 *   <li><b>Switched on</b> ({@code TRUE}): the regular annual price is 12 × the
 *       monthly price, less the plan's annual discount — NONE, PERCENT,
 *       AMOUNT_OFF, or FIXED_PRICE — while today is inside the optional
 *       start/end window. Outside the window the regular annual price applies.</li>
 *   <li>The result is never above the regular annual price and never ≤ 0.</li>
 * </ul>
 *
 * <p>A client's own price is copied from here when the plan is assigned and is
 * never recomputed afterwards, so nothing in this class can change what an
 * existing customer pays, and negotiated prices never pass through it.
 */
public final class AnnualPricing {

    public static final String NONE = "NONE";
    public static final String PERCENT = "PERCENT";
    public static final String AMOUNT_OFF = "AMOUNT_OFF";
    public static final String FIXED_PRICE = "FIXED_PRICE";

    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private AnnualPricing() { }

    /**
     * The five figures shown wherever annual billing is offered.
     *
     * @param discountActive true when a discount is lowering the price today
     * @param discount       regular annual − final annual (0.00 when none)
     */
    public record Quote(BigDecimal regularMonthly, BigDecimal regularAnnual, String discountType,
                        BigDecimal discountValue, boolean discountActive, BigDecimal discount,
                        BigDecimal finalAnnual, BigDecimal monthlyEquivalent, BigDecimal percentSaved,
                        LocalDate discountStart, LocalDate discountEnd) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("regularMonthly", regularMonthly);
            m.put("regularAnnual", regularAnnual);
            m.put("discountType", discountType);
            m.put("discountValue", discountValue);
            m.put("discountActive", discountActive);
            m.put("discount", discount);
            m.put("finalAnnual", finalAnnual);
            m.put("monthlyEquivalent", monthlyEquivalent);
            m.put("percentSaved", percentSaved);
            m.put("discountStart", discountStart == null ? null : discountStart.toString());
            m.put("discountEnd", discountEnd == null ? null : discountEnd.toString());
            return m;
        }
    }

    /** 12 × the plan's monthly price, to the cent (0.00 when the plan has no monthly price). */
    public static BigDecimal regularAnnual(SubscriptionPlan p) {
        BigDecimal monthly = p == null || p.getMonthlyPrice() == null ? BigDecimal.ZERO : p.getMonthlyPrice();
        return monthly.multiply(TWELVE).setScale(2, RoundingMode.HALF_UP);
    }

    /** True when the plan can be taken on annual billing today. */
    public static boolean offered(SubscriptionPlan p) {
        return price(p, AppClock.today()) != null;
    }

    /** Today's annual list price, or null when the plan is not offered annually. */
    public static BigDecimal price(SubscriptionPlan p) {
        return price(p, AppClock.today());
    }

    /** The annual list price on {@code day}, or null when the plan is not offered annually. */
    public static BigDecimal price(SubscriptionPlan p, LocalDate day) {
        Quote q = quote(p, day);
        return q == null ? null : q.finalAnnual();
    }

    /** Today's breakdown, or null when the plan is not offered annually. */
    public static Quote quote(SubscriptionPlan p) {
        return quote(p, AppClock.today());
    }

    /** The breakdown on {@code day}, or null when the plan is not offered annually. */
    public static Quote quote(SubscriptionPlan p, LocalDate day) {
        if (p == null) return null;
        BigDecimal monthly = (p.getMonthlyPrice() == null ? BigDecimal.ZERO : p.getMonthlyPrice())
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal regular = regularAnnual(p);

        if (p.getAnnualEnabled() == null) {                 // legacy: the stored yearly price, as is
            BigDecimal yearly = p.getYearlyPrice();
            if (yearly == null) return null;
            yearly = yearly.setScale(2, RoundingMode.HALF_UP);
            // A legacy yearly price above 12 × monthly is still honoured; it just shows no saving.
            BigDecimal shownRegular = regular.compareTo(yearly) > 0 ? regular : yearly;
            return build(monthly, shownRegular, FIXED_PRICE, yearly, yearly, null, null);
        }
        if (!p.getAnnualEnabled()) return null;

        String type = type(p);
        BigDecimal value = p.getAnnualDiscountValue();
        boolean inWindow = inWindow(p, day);
        BigDecimal finalPrice = regular;
        if (inWindow && value != null && value.signum() > 0) {
            switch (type) {
                case PERCENT -> finalPrice = regular.multiply(HUNDRED.subtract(value))
                        .divide(HUNDRED, 2, RoundingMode.HALF_UP);
                case AMOUNT_OFF -> finalPrice = regular.subtract(value).setScale(2, RoundingMode.HALF_UP);
                case FIXED_PRICE -> finalPrice = value.setScale(2, RoundingMode.HALF_UP);
                default -> { }
            }
        }
        if (FIXED_PRICE.equals(type) && regular.signum() <= 0 && finalPrice.signum() > 0) {
            // A plan with no monthly price but a fixed annual price: nothing to compare it with.
            return build(monthly, finalPrice, type, value, finalPrice, p.getAnnualDiscountStart(), p.getAnnualDiscountEnd());
        }
        if (regular.signum() <= 0) return null;             // nothing to charge annually
        // A misconfigured discount never raises the price and never makes it free.
        if (finalPrice.signum() <= 0 || finalPrice.compareTo(regular) > 0) finalPrice = regular;
        return build(monthly, regular, type, value, finalPrice, p.getAnnualDiscountStart(), p.getAnnualDiscountEnd());
    }

    private static Quote build(BigDecimal monthly, BigDecimal regular, String type, BigDecimal value,
                               BigDecimal finalPrice, LocalDate start, LocalDate end) {
        BigDecimal discount = regular.subtract(finalPrice).setScale(2, RoundingMode.HALF_UP);
        boolean active = discount.signum() > 0;
        BigDecimal percent = active
                ? discount.multiply(HUNDRED).divide(regular, 1, RoundingMode.HALF_UP).stripTrailingZeros()
                : BigDecimal.ZERO;
        if (percent.scale() < 0) percent = percent.setScale(0);
        return new Quote(monthly, regular, type, value, active, discount, finalPrice,
                finalPrice.divide(TWELVE, 2, RoundingMode.HALF_UP), percent, start, end);
    }

    private static String type(SubscriptionPlan p) {
        String t = p.getAnnualDiscountType() == null ? NONE : p.getAnnualDiscountType().trim().toUpperCase();
        return switch (t) {
            case PERCENT, AMOUNT_OFF, FIXED_PRICE -> t;
            default -> NONE;
        };
    }

    private static boolean inWindow(SubscriptionPlan p, LocalDate day) {
        if (day == null) day = AppClock.today();
        return (p.getAnnualDiscountStart() == null || !day.isBefore(p.getAnnualDiscountStart()))
            && (p.getAnnualDiscountEnd() == null || !day.isAfter(p.getAnnualDiscountEnd()));
    }

    /**
     * Checks a plan's annual settings as the Service Admin is about to save them.
     *
     * @return null when valid, otherwise the message to show
     */
    public static String problem(SubscriptionPlan p) {
        if (p == null || !Boolean.TRUE.equals(p.getAnnualEnabled())) return null;
        String raw = p.getAnnualDiscountType() == null ? NONE : p.getAnnualDiscountType().trim().toUpperCase();
        if (!raw.equals(NONE) && !raw.equals(PERCENT) && !raw.equals(AMOUNT_OFF) && !raw.equals(FIXED_PRICE)) {
            return "Choose the annual discount type: none, percent off, amount off or a fixed annual price.";
        }
        BigDecimal regular = regularAnnual(p);
        BigDecimal v = p.getAnnualDiscountValue();
        if (!raw.equals(FIXED_PRICE) && regular.signum() <= 0) {
            return "Set a monthly price before offering annual billing — the annual price is 12 times the monthly price.";
        }
        if (!raw.equals(NONE) && (v == null || v.signum() <= 0)) {
            return raw.equals(FIXED_PRICE) ? "Enter the fixed annual price." : "Enter the annual discount value.";
        }
        if (raw.equals(PERCENT) && v.compareTo(HUNDRED) >= 0) {
            return "The annual discount must be less than 100%.";
        }
        if (raw.equals(AMOUNT_OFF) && v.compareTo(regular) >= 0) {
            return "The annual discount ($" + v.setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + ") must be less than the regular annual price ($" + regular.toPlainString() + ").";
        }
        if (raw.equals(FIXED_PRICE) && regular.signum() > 0 && v.compareTo(regular) > 0) {
            return "The fixed annual price ($" + v.setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + ") cannot be more than the regular annual price ($" + regular.toPlainString()
                    + "), which is 12 times the monthly price.";
        }
        if (p.getAnnualDiscountStart() != null && p.getAnnualDiscountEnd() != null
                && p.getAnnualDiscountEnd().isBefore(p.getAnnualDiscountStart())) {
            return "The annual discount's end date cannot be before its start date.";
        }
        return null;
    }

    // ── no stacking with promotions ────────────────────────────────────────

    /**
     * The price a promotion's discount is taken from. Normally that is the client's
     * regular price. For a yearly client paying a plan's discounted annual list price
     * it is the UNDISCOUNTED annual price (12 × monthly), because an annual discount
     * and a promotion are never combined — see {@link #bestPrice}.
     *
     * @param negotiated true when the client's price is a custom (overridden) price;
     *                   such a price is never an annual-discount price
     */
    public static BigDecimal promotionBase(SubscriptionPlan plan, String frequency, BigDecimal regular, boolean negotiated) {
        if (regular == null || plan == null || negotiated) return regular;
        if (!Boolean.TRUE.equals(plan.getAnnualEnabled())) return regular;
        if (!SubscriptionLifecycleService.YEARLY.equals(frequency)) return regular;
        BigDecimal undiscounted = regularAnnual(plan);
        return undiscounted.compareTo(regular) > 0 ? undiscounted : regular;
    }

    /**
     * What a client pays while a promotion applies: the promotion taken from the
     * undiscounted price, or the client's regular (annual-discount) price — whichever
     * is LOWER. Discounts are never stacked, and a promotion never raises a price.
     * For every client that is not on a discounted annual list price this is exactly
     * {@link PromotionService#promotionalPrice}.
     */
    public static BigDecimal bestPrice(String type, BigDecimal value, BigDecimal regular,
                                       SubscriptionPlan plan, String frequency, boolean negotiated) {
        BigDecimal base = promotionBase(plan, frequency, regular, negotiated);
        BigDecimal price = PromotionService.promotionalPrice(type, value, base);
        if (price == null || regular == null || base.compareTo(regular) == 0) return price;
        return price.compareTo(regular) < 0 ? price : regular;
    }
}
