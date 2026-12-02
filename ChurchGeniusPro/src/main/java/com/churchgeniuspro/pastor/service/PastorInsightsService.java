package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.TextStem;
import com.churchgeniuspro.util.AppClock;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * Preaching History & Insights (Pastor's Corner Phase F). Purely informational counts over the
 * sermons the viewer may read — books and passages preached, topics, series progress, themes from
 * the concept list not yet covered, illustrations used more than once, and what is coming up. No
 * scores, ratings or judgements; private notes are never read for other people's sermons.
 */
@Service
public class PastorInsightsService {

    static final int MAX_SERMONS = 1000;

    private final NamedParameterJdbcTemplate jdbc;
    private final ConceptCatalog concepts;

    public PastorInsightsService(NamedParameterJdbcTemplate jdbc, ConceptCatalog concepts) {
        this.jdbc = jdbc;
        this.concepts = concepts;
    }

    public Map<String, Object> insights(PastorViewer v, String scope) {
        return insights(v, scope, AppClock.today());
    }

    Map<String, Object> insights(PastorViewer v, String scope, LocalDate today) {
        String sc = scope == null || scope.isBlank() ? "mine" : scope.trim();
        if (!Set.of("mine", "shared", "all").contains(sc)) throw PastorException.bad("Unknown scope.");
        String access = SermonLibraryService.accessSql(v, sc);
        MapSqlParameterSource p = new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()).addValue("today", today);
        String base = " FROM pc_sermon s WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND " + access;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", sc);

        // status counts
        Map<String, Integer> status = new LinkedHashMap<>();
        for (String st : List.of("DRAFT", "READY", "PREACHED", "ARCHIVED")) status.put(st, 0);
        jdbc.query("SELECT s.status, COUNT(*)" + base + " GROUP BY s.status", p, rs -> { status.put(rs.getString(1), rs.getInt(2)); });
        out.put("statusCounts", status);
        out.put("total", status.values().stream().mapToInt(Integer::intValue).sum());

        // preached per year (by preaching date)
        List<Map<String, Object>> perYear = jdbc.query("SELECT EXTRACT(YEAR FROM s.preach_date) AS y, COUNT(*)" + base
                + " AND s.preach_date IS NOT NULL AND s.preach_date <= :today GROUP BY y ORDER BY y DESC LIMIT 10", p,
                (rs, i) -> Map.of("year", rs.getInt(1), "count", rs.getInt(2)));
        out.put("perYear", perYear);

        // books of the Bible
        Map<Integer, Integer> byBook = new TreeMap<>();
        jdbc.query("SELECT r.book_no, COUNT(DISTINCT s.id) FROM pc_sermon_ref r JOIN pc_sermon s ON s.id = r.sermon_id AND s.app_client_id = r.app_client_id"
                + " WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND " + access + " GROUP BY r.book_no", p,
                rs -> { byBook.put(rs.getInt(1), rs.getInt(2)); });
        List<Map<String, Object>> books = new ArrayList<>();
        byBook.forEach((b, n) -> books.add(Map.of("bookNo", b, "book", BibleBooks.name(b), "sermons", n, "testament", b <= 39 ? "OT" : "NT")));
        books.sort((a, b) -> Integer.compare((Integer) b.get("sermons"), (Integer) a.get("sermons")));
        out.put("books", books);
        List<String> notYet = new ArrayList<>();
        for (int b = 1; b <= BibleBooks.count(); b++) if (!byBook.containsKey(b)) notYet.add(BibleBooks.name(b));
        out.put("booksNotYetUsed", notYet);
        int ot = 0, nt = 0;
        for (var e : byBook.entrySet()) { if (e.getKey() <= 39) ot += e.getValue(); else nt += e.getValue(); }
        out.put("testaments", Map.of("OT", ot, "NT", nt));

        // most-used passages
        out.put("passages", jdbc.query("SELECT r.book_no, r.chapter, r.verse_from, r.verse_to, COUNT(DISTINCT s.id) AS n"
                        + " FROM pc_sermon_ref r JOIN pc_sermon s ON s.id = r.sermon_id AND s.app_client_id = r.app_client_id"
                        + " WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND " + access
                        + " GROUP BY r.book_no, r.chapter, r.verse_from, r.verse_to HAVING COUNT(DISTINCT s.id) > 1 ORDER BY n DESC LIMIT 15", p,
                (rs, i) -> {
                    BibleBooks.Ref r = BibleBooks.of(rs.getInt(1), rs.getInt(2), (Integer) rs.getObject(3, Integer.class), (Integer) rs.getObject(4, Integer.class));
                    return Map.of("ref", r == null ? "" : r.label(), "sermons", rs.getInt(5));
                }));

        // topics (tags)
        out.put("topics", jdbc.query("SELECT t.name, COUNT(DISTINCT s.id) AS n FROM pc_sermon_tag st JOIN pc_tag t ON t.id = st.tag_id AND t.app_client_id = st.app_client_id"
                        + " JOIN pc_sermon s ON s.id = st.sermon_id AND s.app_client_id = st.app_client_id"
                        + " WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND " + access + " GROUP BY t.name ORDER BY n DESC, t.name LIMIT 30", p,
                (rs, i) -> Map.of("tag", rs.getString(1), "sermons", rs.getInt(2))));

        // series progress (own series only)
        out.put("series", jdbc.query("SELECT se.id, se.name, se.start_date, se.end_date, COUNT(s.id) AS total,"
                        + " SUM(CASE WHEN s.status = 'PREACHED' THEN 1 ELSE 0 END) AS preached"
                        + " FROM pc_series se LEFT JOIN pc_sermon s ON s.series_id = se.id AND s.app_client_id = se.app_client_id AND s.deleted_at IS NULL"
                        + " WHERE se.app_client_id = :cid AND se.owner_login_id = :me AND se.deleted_at IS NULL"
                        + " GROUP BY se.id, se.name, se.start_date, se.end_date ORDER BY se.start_date DESC NULLS LAST, se.id DESC LIMIT 50", p,
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("name", rs.getString(2));
                    m.put("startDate", String.valueOf(rs.getObject(3)));
                    m.put("endDate", String.valueOf(rs.getObject(4)));
                    int total = rs.getInt(5), preached = rs.getInt(6);
                    m.put("sermons", total);
                    m.put("preached", preached);
                    m.put("completed", total > 0 && total == preached);
                    return m;
                }));

        // text for themes and illustrations
        List<long[]> ids = new ArrayList<>();
        Map<Long, String> titles = new HashMap<>();
        Map<Long, StringBuilder> text = new HashMap<>();
        jdbc.query("SELECT s.id, s.title, COALESCE(s.subject,''), s.owner_login_id" + base + " ORDER BY s.id DESC LIMIT " + MAX_SERMONS, p, rs -> {
            long id = rs.getLong(1);
            titles.put(id, rs.getString(2));
            text.put(id, new StringBuilder(rs.getString(2)).append(' ').append(rs.getString(3)));
            ids.add(new long[]{id, rs.getLong(4)});
        });
        List<Map<String, Object>> illustrations = new ArrayList<>();
        if (!ids.isEmpty()) {
            List<Long> idList = ids.stream().map(a -> a[0]).toList();
            Set<Long> mine = new HashSet<>();
            for (long[] a : ids) if (a[1] == v.loginId()) mine.add(a[0]);
            jdbc.query("SELECT sermon_id, kind, COALESCE(title,''), COALESCE(body_text,'') FROM pc_sermon_section WHERE app_client_id = :cid AND sermon_id IN (:ids)",
                    new MapSqlParameterSource(p.getValues()).addValue("ids", idList), rs -> {
                        long sid = rs.getLong(1);
                        String kind = rs.getString(2);
                        if ("NOTES".equals(kind) && !mine.contains(sid)) return;
                        String body = rs.getString(4);
                        StringBuilder b = text.get(sid);
                        if (b != null && b.length() < 40000) b.append(' ').append(rs.getString(3)).append(' ').append(body.length() > 8000 ? body.substring(0, 8000) : body);
                        if ("ILLUSTRATION".equals(kind) && body.trim().length() >= 40) {
                            illustrations.add(Map.of("sermonId", sid, "text", body.trim()));
                        }
                    });
        }
        out.put("themesNotCovered", themesNotCovered(text.values()));
        out.put("repeatedIllustrations", repeated(illustrations, titles));

        // upcoming
        out.put("upcoming", jdbc.query("SELECT s.id, s.title, s.status, s.preach_date, s.prep_deadline" + base
                        + " AND s.preach_date >= :today ORDER BY s.preach_date, s.id LIMIT 20", p,
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("title", rs.getString(2));
                    m.put("status", rs.getString(3));
                    m.put("preachDate", String.valueOf(rs.getObject(4)));
                    Object dl = rs.getObject(5);
                    m.put("prepDeadline", dl == null ? null : String.valueOf(dl));
                    return m;
                }));
        out.put("note", "These figures describe what has been recorded in Pastor's Corner. They are not a measure of anyone's preaching.");
        return out;
    }

    /** Concept-list themes whose words appear in none of the sermons (alphabetical). */
    List<String> themesNotCovered(Collection<StringBuilder> texts) {
        Set<String> words = new HashSet<>();
        for (StringBuilder t : texts) {
            for (String w : t.toString().toLowerCase(Locale.ROOT).split("[^a-z']+")) if (w.length() > 2) words.add(TextStem.stem(w));
        }
        List<String> out = new ArrayList<>();
        for (ConceptCatalog.Theme th : concepts.themes()) {
            boolean hit = false;
            for (String term : th.terms()) {
                for (String w : term.toLowerCase(Locale.ROOT).split("\\s+")) {
                    if (w.length() > 2 && words.contains(TextStem.stem(w))) { hit = true; break; }
                }
                if (hit) break;
            }
            if (!hit) out.add(th.name());
        }
        Collections.sort(out);
        return out;
    }

    /** Illustrations whose words largely match one in another sermon (Jaccard ≥ 0.6 over word sets). */
    static List<Map<String, Object>> repeated(List<Map<String, Object>> ills, Map<Long, String> titles) {
        int n = Math.min(ills.size(), 400);
        List<Set<String>> sets = new ArrayList<>();
        for (int i = 0; i < n; i++) sets.add(words((String) ills.get(i).get("text")));
        boolean[] used = new boolean[n];
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < n && out.size() < 20; i++) {
            if (used[i]) continue;
            Set<Long> sermons = new LinkedHashSet<>();
            sermons.add((Long) ills.get(i).get("sermonId"));
            for (int j = i + 1; j < n; j++) {
                if (used[j]) continue;
                if (jaccard(sets.get(i), sets.get(j)) >= 0.6) {
                    used[j] = true;
                    sermons.add((Long) ills.get(j).get("sermonId"));
                }
            }
            if (sermons.size() > 1) {
                String t = (String) ills.get(i).get("text");
                List<Map<String, Object>> ss = new ArrayList<>();
                for (Long id : sermons) ss.add(Map.of("id", id, "title", titles.getOrDefault(id, "")));
                out.add(Map.of("excerpt", t.length() > 160 ? t.substring(0, 160) + "…" : t, "sermons", ss));
            }
        }
        return out;
    }

    static Set<String> words(String s) {
        Set<String> out = new HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^a-z0-9']+")) if (w.length() > 2) out.add(w);
        return out;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        for (String x : a) if (b.contains(x)) inter++;
        return inter / (double) (a.size() + b.size() - inter);
    }
}
