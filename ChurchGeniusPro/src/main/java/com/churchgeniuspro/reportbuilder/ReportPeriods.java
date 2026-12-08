package com.churchgeniuspro.reportbuilder;

import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Period arithmetic for the Report Builder (2026-12-08). Dates are inclusive at both ends.
 *
 * <p>Comparison rules:
 * <ul>
 *   <li><b>previous</b> — the period immediately before, of the same length. A period made of
 *       whole calendar months (1st to month-end) steps back that many whole months, so March
 *       compares with February (28/29 days), not with "the 31 days before March".</li>
 *   <li><b>last_year</b> — the same dates one year earlier; a period ending on a month-end
 *       still ends on that month's end (Feb 28, 2025 ↔ Feb 29, 2024).</li>
 * </ul>
 */
public final class ReportPeriods {

    private ReportPeriods() {}

    public static final int MIN_YEAR = 2000;
    public static final int MAX_DAYS = 366 * 5;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    /** An inclusive date range. */
    public record Range(LocalDate from, LocalDate to) {
        public String label() { return from.format(DAY) + " – " + to.format(DAY); }
        /** First day after the range, for {@code date < :toExclusive} queries. */
        public LocalDate toExclusive() { return to.plusDays(1); }
        public boolean wholeMonths() {
            return from.getDayOfMonth() == 1 && to.equals(YearMonth.from(to).atEndOfMonth());
        }
    }

    /** The period for a preset, or the custom dates. Throws {@link IllegalArgumentException} with a message for the user. */
    public static Range resolve(String preset, LocalDate from, LocalDate to, LocalDate today) {
        String p = preset == null ? "" : preset.trim().toLowerCase(Locale.ROOT);
        YearMonth ym = YearMonth.from(today);
        Range r = switch (p) {
            case "this_month"   -> new Range(ym.atDay(1), ym.atEndOfMonth());
            case "last_month"   -> new Range(ym.minusMonths(1).atDay(1), ym.minusMonths(1).atEndOfMonth());
            case "this_quarter" -> quarter(ym);
            case "last_quarter" -> quarter(ym.minusMonths(3));
            case "ytd"          -> new Range(LocalDate.of(today.getYear(), 1, 1), today);
            case "this_year"    -> new Range(LocalDate.of(today.getYear(), 1, 1), LocalDate.of(today.getYear(), 12, 31));
            case "last_year"    -> new Range(LocalDate.of(today.getYear() - 1, 1, 1), LocalDate.of(today.getYear() - 1, 12, 31));
            case "custom", ""   -> {
                if (from == null || to == null) throw new IllegalArgumentException("Choose a start date and an end date.");
                yield new Range(from, to);
            }
            default -> throw new IllegalArgumentException("Unknown period.");
        };
        if (r.to().isBefore(r.from())) throw new IllegalArgumentException("The end date is before the start date.");
        if (r.from().getYear() < MIN_YEAR || r.to().getYear() > today.getYear() + 1) throw new IllegalArgumentException("Choose dates between " + MIN_YEAR + " and next year.");
        if (ChronoUnit.DAYS.between(r.from(), r.to()) + 1 > MAX_DAYS) throw new IllegalArgumentException("Choose a period of five years or less.");
        return r;
    }

    private static Range quarter(YearMonth ym) {
        YearMonth first = ym.withMonth(((ym.getMonthValue() - 1) / 3) * 3 + 1);
        return new Range(first.atDay(1), first.plusMonths(2).atEndOfMonth());
    }

    /** The comparison period, or null for "none". */
    public static Range compare(String mode, Range r) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "", "none": return null;
            case "previous": {
                if (r.wholeMonths()) {
                    int months = (int) ChronoUnit.MONTHS.between(YearMonth.from(r.from()), YearMonth.from(r.to())) + 1;
                    YearMonth start = YearMonth.from(r.from()).minusMonths(months);
                    return new Range(start.atDay(1), YearMonth.from(r.from()).minusMonths(1).atEndOfMonth());
                }
                long days = ChronoUnit.DAYS.between(r.from(), r.to()) + 1;
                return new Range(r.from().minusDays(days), r.from().minusDays(1));
            }
            case "last_year": {
                LocalDate to = r.to().minus(Period.ofYears(1));
                if (r.to().equals(YearMonth.from(r.to()).atEndOfMonth())) to = YearMonth.from(to).atEndOfMonth();
                return new Range(r.from().minusYears(1), to);
            }
            default: throw new IllegalArgumentException("Unknown comparison.");
        }
    }
}
