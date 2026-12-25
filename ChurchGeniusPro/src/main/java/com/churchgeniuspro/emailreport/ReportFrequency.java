package com.churchgeniuspro.emailreport;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** How often a report is sent, and the days each one covers (2026-12-25). */
public enum ReportFrequency {
    DAILY("Daily", "daily"), WEEKLY("Weekly", "weekly"), MONTHLY("Monthly", "monthly"), YEARLY("Yearly", "yearly");

    /** The days a report covers: {@code from} inclusive, {@code to} exclusive. */
    public record Period(LocalDate from, LocalDate to, String label) {
        public boolean singleDay() { return from.plusDays(1).equals(to); }
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US);
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("MMM d", Locale.US);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US);

    private final String label;
    private final String word;

    ReportFrequency(String label, String word) { this.label = label; this.word = word; }

    public String label() { return label; }
    /** Lower case, for sentences: "your daily report". */
    public String word() { return word; }

    /**
     * The period a report sent on the morning of {@code today} covers: yesterday; the seven
     * days ending yesterday; last calendar month; last calendar year.
     */
    public Period periodFor(LocalDate today) {
        switch (this) {
            case WEEKLY: {
                LocalDate from = today.minusDays(7);
                return new Period(from, today, from.format(SHORT) + " to " + today.minusDays(1).format(SHORT) + ", " + today.minusDays(1).getYear());
            }
            case MONTHLY: {
                LocalDate from = today.minusMonths(1).withDayOfMonth(1);
                return new Period(from, from.plusMonths(1), from.format(MONTH));
            }
            case YEARLY: {
                LocalDate from = LocalDate.of(today.getYear() - 1, 1, 1);
                return new Period(from, from.plusYears(1), String.valueOf(from.getYear()));
            }
            default:
                return new Period(today.minusDays(1), today, today.minusDays(1).format(DAY));
        }
    }
}
