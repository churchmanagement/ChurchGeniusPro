package com.churchgeniuspro.export;

import java.util.List;

/**
 * Turns format-neutral {@link JournalEntry journal entries} into the file(s) one
 * accounting program imports (2026-12-07).
 *
 * <p>To support another program (QuickBooks Desktop's IIF, for example) add a class
 * that implements this interface and annotate it {@code @Component}: the export
 * service, the screen and the account mapping pick it up by its {@link #id()}. Nothing
 * else changes.
 */
public interface AccountingExportWriter {

    /** Stable key used in requests and to keep each format's account names apart, e.g. {@code QBO}. */
    String id();

    /** Shown on the export screen. */
    String label();

    /** One file's worth of output. */
    record ExportFile(String fileName, String contentType, byte[] content, int rows) { }

    /**
     * @param baseName file name without extension or part number
     * @return one or more files; a journal entry is never split across two files
     */
    List<ExportFile> write(List<JournalEntry> entries, String baseName);
}
