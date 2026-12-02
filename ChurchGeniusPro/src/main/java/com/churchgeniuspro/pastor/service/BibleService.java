package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.TextStem;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bible research for Pastor's Corner (Phase D): passages, keyword search, side-by-side comparison
 * and cross-references from the bundled public-domain text (KJV, WEB, ASV) and the OpenBible.info
 * cross-reference data (CC-BY), plus each login's private favourite references.
 *
 * <p>Verse text always comes from {@code pc_bible_verse} — never from an AI model. {@link #verify}
 * is what the AI assistant uses to drop references that do not exist.
 */
@Service
public class BibleService {

    public static final String XREF_CREDIT = "Cross-references: OpenBible.info (CC-BY).";
    static final int MAX_PASSAGE_VERSES = 200;

    private final NamedParameterJdbcTemplate jdbc;

    public BibleService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static String translation(String t) {
        String s = t == null ? "" : t.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) return "KJV";
        if (!BibleTextLoader.TRANSLATIONS.contains(s)) throw PastorException.bad("Only KJV, WEB and ASV (public domain) are available.");
        return s;
    }

    public static BibleBooks.Ref parseOrBad(String ref) {
        BibleBooks.Ref r = BibleBooks.parse(ref);
        if (r == null) throw PastorException.bad("“" + (ref == null ? "" : ref) + "” is not a Bible reference I recognise. Try “John 3:16” or “Psalm 23”.");
        return r;
    }

    /** How many verses each translation holds (0 while the loader is still running). */
    public Map<String, Integer> status() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String tr : BibleTextLoader.TRANSLATIONS) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pc_bible_verse WHERE translation = :t", Map.of("t", tr), Integer.class);
            out.put(tr, n == null ? 0 : n);
        }
        return out;
    }

    /** The verses of a reference in one translation: [{verse, text}]. A whole-chapter reference returns the chapter. */
    public List<Map<String, Object>> verses(BibleBooks.Ref r, String translation) {
        MapSqlParameterSource p = new MapSqlParameterSource("t", translation(translation)).addValue("b", r.bookNo()).addValue("c", r.chapter());
        String range = "";
        if (r.verseFrom() != null) {
            range = " AND verse BETWEEN :vf AND :vt";
            p.addValue("vf", r.verseFrom()).addValue("vt", r.verseTo() == null ? r.verseFrom() : r.verseTo());
        }
        return jdbc.query("SELECT verse, text FROM pc_bible_verse WHERE translation = :t AND book_no = :b AND chapter = :c" + range
                + " ORDER BY verse LIMIT " + MAX_PASSAGE_VERSES, p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("verse", rs.getInt("verse"));
            m.put("text", rs.getString("text"));
            return m;
        });
    }

    /** A passage with its label, translation and verses; {@code found=false} when the text has no such verses. */
    public Map<String, Object> passage(String ref, String translation) {
        BibleBooks.Ref r = parseOrBad(ref);
        String tr = translation(translation);
        List<Map<String, Object>> vs = verses(r, tr);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ref", r.label());
        out.put("bookNo", r.bookNo());
        out.put("chapter", r.chapter());
        out.put("verseFrom", r.verseFrom());
        out.put("verseTo", r.verseTo());
        out.put("translation", tr);
        out.put("verses", vs);
        out.put("found", !vs.isEmpty());
        out.put("chapters", BibleBooks.chapters(r.bookNo()));
        out.put("book", BibleBooks.name(r.bookNo()));
        return out;
    }

    /** Plain text of a passage, verse numbers inline ("16 For God so loved…"); "" when not found. */
    public String text(BibleBooks.Ref r, String translation) {
        StringBuilder b = new StringBuilder();
        for (Map<String, Object> v : verses(r, translation)) {
            if (b.length() > 0) b.append(' ');
            if (r.verseFrom() == null || !r.verseFrom().equals(r.verseTo() == null ? r.verseFrom() : r.verseTo()))
                b.append(v.get("verse")).append(' ');
            b.append(v.get("text"));
        }
        return b.toString();
    }

    /**
     * Whether the reference exists in the bundled text: the first and the last verse must both exist
     * (in any of the three translations, as WEB numbers a few verses differently). Null when the
     * Bible text is not loaded yet, so callers can say "could not be checked" instead of guessing.
     */
    public Boolean verify(BibleBooks.Ref r) {
        if (r == null) return false;
        Integer loaded = jdbc.queryForObject("SELECT COUNT(*) FROM pc_bible_verse WHERE translation = 'KJV' AND book_no = 1 AND chapter = 1",
                Map.of(), Integer.class);
        if (loaded == null || loaded == 0) return null;
        int first = r.verseFrom() == null ? 1 : r.verseFrom();
        int last = r.verseTo() == null ? first : r.verseTo();
        Integer n = jdbc.queryForObject("SELECT COUNT(DISTINCT verse) FROM pc_bible_verse WHERE book_no = :b AND chapter = :c AND verse IN (:v)",
                new MapSqlParameterSource("b", r.bookNo()).addValue("c", r.chapter()).addValue("v", List.of(first, last)), Integer.class);
        return n != null && n == (first == last ? 1 : 2);
    }

    /** Words search (every word must appear, matched by stem) in one translation; newest-to-oldest canon order. */
    public Map<String, Object> search(String query, String translation, int limit) {
        String tr = translation(translation);
        List<String> stems = TextStem.terms(query);
        if (stems.isEmpty()) throw PastorException.bad("Type a word or two to search for.");
        if (stems.size() > 8) stems = stems.subList(0, 8);
        MapSqlParameterSource p = new MapSqlParameterSource("t", tr);
        StringBuilder where = new StringBuilder("translation = :t");
        for (int i = 0; i < stems.size(); i++) {
            where.append(" AND LOWER(text) LIKE :w").append(i).append(" ESCAPE '!'");
            p.addValue("w" + i, "%" + SermonLibraryService.likeEscape(stems.get(i)) + "%");
        }
        int lim = Math.max(1, Math.min(limit, 200));
        List<Map<String, Object>> rows = jdbc.query("SELECT book_no, chapter, verse, text FROM pc_bible_verse WHERE " + where
                + " ORDER BY book_no, chapter, verse LIMIT " + (lim + 1), p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            BibleBooks.Ref r = BibleBooks.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), null);
            m.put("ref", r == null ? "" : r.label());
            m.put("text", rs.getString(4));
            return m;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("translation", tr);
        out.put("terms", stems);
        out.put("more", rows.size() > lim);
        out.put("results", rows.size() > lim ? rows.subList(0, lim) : rows);
        return out;
    }

    /** The same passage in several translations side by side. */
    public Map<String, Object> compare(String ref, List<String> translations) {
        BibleBooks.Ref r = parseOrBad(ref);
        List<String> trs = translations == null || translations.isEmpty() ? BibleTextLoader.TRANSLATIONS : translations;
        List<Map<String, Object>> cols = new ArrayList<>();
        for (String t : trs) {
            String tr = translation(t);
            cols.add(Map.of("translation", tr, "verses", verses(r, tr)));
        }
        return Map.of("ref", r.label(), "columns", cols);
    }

    /** Cross-references for the verses of a reference (first 5 verses), strongest first, with KJV/WEB/ASV text. */
    public Map<String, Object> xrefs(String ref, String translation) {
        BibleBooks.Ref r = parseOrBad(ref);
        String tr = translation(translation);
        int from = r.verseFrom() == null ? 1 : r.verseFrom();
        int to = Math.min(r.verseTo() == null ? (r.verseFrom() == null ? from + 4 : from) : r.verseTo(), from + 4);
        List<Map<String, Object>> rows = jdbc.query("SELECT to_book, to_chapter, to_verse_from, to_verse_to, votes FROM pc_bible_xref"
                        + " WHERE from_book = :b AND from_chapter = :c AND from_verse BETWEEN :f AND :t ORDER BY votes DESC LIMIT 25",
                new MapSqlParameterSource("b", r.bookNo()).addValue("c", r.chapter()).addValue("f", from).addValue("t", to), (rs, i) -> {
                    BibleBooks.Ref x = BibleBooks.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4));
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ref", x == null ? "" : x.label());
                    m.put("votes", rs.getInt(5));
                    return m;
                });
        List<Map<String, Object>> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Map<String, Object> m : rows) {
            String label = (String) m.get("ref");
            if (label.isEmpty() || !seen.add(label)) continue;
            BibleBooks.Ref x = BibleBooks.parse(label);
            m.put("text", x == null ? "" : text(x, tr));
            out.add(m);
        }
        return Map.of("ref", r.label(), "translation", tr, "xrefs", out, "credit", XREF_CREDIT);
    }

    /* ── favourites (private to the login) ─────────────────────────────── */

    public List<Map<String, Object>> favorites(PastorViewer v) {
        return jdbc.query("SELECT id, book_no, chapter, verse_from, verse_to, translation, note FROM pc_favorite_ref"
                        + " WHERE app_client_id = :cid AND owner_login_id = :me ORDER BY created_at DESC, id DESC LIMIT 500",
                new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()), (rs, i) -> {
                    BibleBooks.Ref x = BibleBooks.of(rs.getInt(2), rs.getInt(3), (Integer) rs.getObject(4, Integer.class), (Integer) rs.getObject(5, Integer.class));
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("ref", x == null ? "" : x.label());
                    m.put("translation", rs.getString(6));
                    m.put("note", rs.getString(7));
                    return m;
                });
    }

    public Map<String, Object> addFavorite(PastorViewer v, String ref, String translation, String note) {
        BibleBooks.Ref r = parseOrBad(ref);
        String n = note == null ? "" : note.trim();
        if (n.length() > 1000) throw PastorException.bad("The note can be at most 1000 characters.");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM pc_favorite_ref WHERE app_client_id = :cid AND owner_login_id = :me",
                new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()), Integer.class);
        if (count != null && count >= 500) throw PastorException.bad("You can keep at most 500 favourite references.");
        jdbc.update("INSERT INTO pc_favorite_ref (app_client_id, owner_login_id, book_no, chapter, verse_from, verse_to, translation, note, created_at)"
                        + " VALUES (:cid, :me, :b, :c, :vf, :vt, :t, :n, CURRENT_TIMESTAMP)",
                new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()).addValue("b", r.bookNo()).addValue("c", r.chapter())
                        .addValue("vf", r.verseFrom()).addValue("vt", r.verseTo()).addValue("t", translation(translation)).addValue("n", n.isEmpty() ? null : n));
        return Map.of("added", r.label());
    }

    public Map<String, Object> removeFavorite(PastorViewer v, long id) {
        int n = jdbc.update("DELETE FROM pc_favorite_ref WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me",
                new MapSqlParameterSource("id", id).addValue("cid", v.clientId()).addValue("me", v.loginId()));
        if (n == 0) throw new PastorException(404, "NOT_FOUND", "That favourite was not found.");
        return Map.of("removed", true);
    }
}
