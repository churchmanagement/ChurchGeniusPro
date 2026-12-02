package com.churchgeniuspro.pastor.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Loads the bundled public-domain Bible text (KJV, WEB, ASV) and the OpenBible.info
 * cross-references into {@code pc_bible_verse} / {@code pc_bible_xref} the first time the app starts
 * with empty tables. Runs on a background thread so start-up is never delayed; each translation is
 * loaded in one transaction-free batch pass and skipped when rows already exist. Text is inserted
 * exactly as bundled (built by tools/build-bible-data.py) — never edited.
 */
@Component
@Order(90)
public class BibleTextLoader implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BibleTextLoader.class);
    public static final List<String> TRANSLATIONS = List.of("KJV", "WEB", "ASV");

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private volatile boolean done;

    public BibleTextLoader(JdbcTemplate jdbc, @Value("${pastor.bible.autoload:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    public boolean isDone() { return done; }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) { done = true; return; }
        Thread t = new Thread(this::loadAll, "pastor-bible-loader");
        t.setDaemon(true);
        t.start();
    }

    /** Loads whatever is missing. Safe to call more than once. */
    public void loadAll() {
        try {
            for (String tr : TRANSLATIONS) loadTranslation(tr);
            loadXrefs();
        } catch (Exception e) {
            log.warn("Pastor's Corner: Bible text could not be loaded ({}) — Bible research stays unavailable until the next start", e.getClass().getSimpleName(), e);
        } finally {
            done = true;
        }
    }

    void loadTranslation(String tr) throws Exception {
        Integer have = jdbc.queryForObject("SELECT COUNT(*) FROM pc_bible_verse WHERE translation = ?", Integer.class, tr);
        if (have != null && have > 30000) return;
        if (have != null && have > 0) jdbc.update("DELETE FROM pc_bible_verse WHERE translation = ?", tr);   // half-loaded: start again
        long start = System.currentTimeMillis();
        int n = 0;
        List<Object[]> batch = new ArrayList<>(2000);
        try (BufferedReader r = open("/pastor/bible/" + tr.toLowerCase() + ".tsv.gz")) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t", 4);
                if (f.length < 4) continue;
                batch.add(new Object[]{tr, Integer.valueOf(f[0]), Integer.valueOf(f[1]), Integer.valueOf(f[2]), f[3]});
                if (batch.size() == 2000) { insertVerses(batch); n += batch.size(); batch.clear(); }
            }
        }
        if (!batch.isEmpty()) { insertVerses(batch); n += batch.size(); }
        log.info("Pastor's Corner: loaded {} verses of {} in {} ms", n, tr, System.currentTimeMillis() - start);
    }

    private void insertVerses(List<Object[]> rows) {
        jdbc.batchUpdate("INSERT INTO pc_bible_verse (translation, book_no, chapter, verse, text) VALUES (?, ?, ?, ?, ?)", rows);
    }

    void loadXrefs() throws Exception {
        Integer have = jdbc.queryForObject("SELECT COUNT(*) FROM pc_bible_xref", Integer.class);
        if (have != null && have > 100000) return;
        if (have != null && have > 0) jdbc.update("DELETE FROM pc_bible_xref");
        int n = 0;
        List<Object[]> batch = new ArrayList<>(5000);
        try (BufferedReader r = open("/pastor/bible/xref.tsv.gz")) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t");
                if (f.length < 8) continue;
                Object[] row = new Object[8];
                for (int i = 0; i < 8; i++) row[i] = Integer.valueOf(f[i]);
                batch.add(row);
                if (batch.size() == 5000) { insertXrefs(batch); n += batch.size(); batch.clear(); }
            }
        }
        if (!batch.isEmpty()) { insertXrefs(batch); n += batch.size(); }
        log.info("Pastor's Corner: loaded {} cross-references (OpenBible.info, CC-BY)", n);
    }

    private void insertXrefs(List<Object[]> rows) {
        jdbc.batchUpdate("INSERT INTO pc_bible_xref (from_book, from_chapter, from_verse, to_book, to_chapter, to_verse_from, to_verse_to, votes)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private static BufferedReader open(String resource) throws Exception {
        InputStream in = BibleTextLoader.class.getResourceAsStream(resource);
        if (in == null) throw new IllegalStateException(resource + " is missing");
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
    }
}
