package com.churchgeniuspro.export;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * QuickBooks Online "Import journal entries" CSV (2026-12-07).
 *
 * <p>Columns as QuickBooks Online's importer names them: Journal No, Journal Date,
 * Account Name, Debits, Credits, Description, Name. QuickBooks accepts fewer than
 * 1,000 rows per file, so the output is split into parts of at most
 * {@link #MAX_ROWS_PER_FILE} rows, always between journal entries. Accounts are
 * matched by NAME and must already exist in QuickBooks' chart of accounts; a
 * sub-account is written {@code Parent:Sub}, which is why the church maps its funds
 * and purposes to account names before exporting.
 */
@Component
public class QuickBooksOnlineJournalWriter implements AccountingExportWriter {

    public static final String ID = "QBO";
    /** Data rows per file, safely under QuickBooks Online's 1,000-row limit (the header is extra). */
    public static final int MAX_ROWS_PER_FILE = 900;
    static final String HEADER = "Journal No,Journal Date,Account Name,Debits,Credits,Description,Name";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    @Override public String id() { return ID; }

    @Override public String label() { return "QuickBooks Online (journal entries CSV)"; }

    @Override
    public List<ExportFile> write(List<JournalEntry> entries, String baseName) {
        List<List<JournalEntry>> parts = new ArrayList<>();
        List<JournalEntry> current = new ArrayList<>();
        int rows = 0;
        for (JournalEntry e : entries) {
            int n = e.lines().size();
            if (!current.isEmpty() && rows + n > MAX_ROWS_PER_FILE) {
                parts.add(current);
                current = new ArrayList<>();
                rows = 0;
            }
            current.add(e);
            rows += n;
        }
        if (!current.isEmpty() || parts.isEmpty()) parts.add(current);

        List<ExportFile> out = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            StringBuilder sb = new StringBuilder(HEADER).append("\r\n");
            int count = 0;
            for (JournalEntry e : parts.get(i)) {
                for (JournalEntry.Line l : e.lines()) {
                    sb.append(cell(e.number())).append(',')
                      .append(e.date().format(DATE)).append(',')
                      .append(cell(l.account())).append(',')
                      .append(money(l.debit())).append(',')
                      .append(money(l.credit())).append(',')
                      .append(cell(text(l.description()))).append(',')
                      .append(cell(text(l.name()))).append("\r\n");
                    count++;
                }
            }
            String name = baseName + (parts.size() > 1 ? "-part" + (i + 1) + "of" + parts.size() : "") + ".csv";
            out.add(new ExportFile(name, "text/csv; charset=UTF-8", sb.toString().getBytes(StandardCharsets.UTF_8), count));
        }
        return out;
    }

    private static String money(BigDecimal v) {
        return v == null ? "" : v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /**
     * Free text typed by people (notes, names). A value that a spreadsheet would run
     * as a formula gets a leading space, which QuickBooks ignores and Excel treats as text.
     */
    static String text(String s) {
        if (s == null) return "";
        String t = s.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (!t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0) t = " " + t;
        return t.length() > 400 ? t.substring(0, 400) : t;
    }

    /** RFC 4180 quoting. */
    static String cell(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0
                && !s.startsWith(" ") && !s.endsWith(" ")) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }
}
