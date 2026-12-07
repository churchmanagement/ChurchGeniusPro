package com.churchgeniuspro.export;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One balanced journal entry in the format-neutral form every accounting export is
 * built from (2026-12-07). {@link AccountingExportService} produces these from the
 * church's income and expenses; an {@link AccountingExportWriter} turns them into a
 * file for one accounting program. Nothing here knows about QuickBooks.
 *
 * @param number unique, stable reference for the entry (the same data always gives the same number)
 */
public record JournalEntry(String number, LocalDate date, List<Line> lines) {

    /**
     * @param debit  amount on the debit side, or null
     * @param credit amount on the credit side, or null — exactly one of the two is set
     * @param name   the person or payee, when the export is per transaction; else null
     */
    public record Line(String account, BigDecimal debit, BigDecimal credit, String description, String name) { }

    public BigDecimal totalDebits() {
        return lines.stream().map(Line::debit).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal totalCredits() {
        return lines.stream().map(Line::credit).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public boolean balanced() {
        return totalDebits().compareTo(totalCredits()) == 0;
    }
}
