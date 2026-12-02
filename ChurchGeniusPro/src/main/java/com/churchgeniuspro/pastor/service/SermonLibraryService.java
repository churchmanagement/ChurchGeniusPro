package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.TextStem;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Sermon Library (Phase B): filtered lists, search across the pastor's sermons (keyword,
 * concept and Bible-reference) and side-by-side compare.
 *
 * <p>Every statement filters by the session's church and by the privacy rule in SQL — the
 * viewer's own sermons, plus (only when the viewer may read them) sermons other logins of the same
 * church marked "Shared with church staff". Private-notes sections of another login's sermon never
 * enter a query result. Read-only: nothing here writes.
 *
 * <p>Search uses stems ("forgiveness" → {@code forgiv}) as case-insensitive substring matches,
 * which behaves the same on PostgreSQL and H2; semantic (embedding) search is Phase E.
 */
@Service
public class SermonLibraryService {

    public static final int PAGE_MAX = 100;
    static final int SEARCH_RESULTS = 30;
    static final int SEARCH_ROW_CAP = 3000;

    private final NamedParameterJdbcTemplate jdbc;
    private final ConceptCatalog concepts;

    public SermonLibraryService(NamedParameterJdbcTemplate jdbc, ConceptCatalog concepts) {
        this.jdbc = jdbc;
        this.concepts = concepts;
    }

    /** The access predicate for alias {@code s}: own sermons, or STAFF-shared ones when allowed. */
    static String accessSql(PastorViewer v, String scope) {
        String shared = v.canShared() ? "(s.owner_login_id <> :me AND s.visibility = 'STAFF')" : "1 = 0";
        return switch (scope) {
            case "mine" -> "s.owner_login_id = :me";
            case "shared" -> shared;
            default -> "(s.owner_login_id = :me OR " + shared + ")";
        };
    }

    /* ═══ list ═══════════════════════════════════════════════════════════════ */

    /**
     * @param f filters: scope mine|shared|all, view active|archived|deleted|all, status, seriesId,
     *          tagId, bookNo, favorite, from, to, q (title / subject / reference contains),
     *          sort updated|preach|title, offset, limit
     */
    public Map<String, Object> list(PastorViewer v, Map<String, String> f) {
        String scope = pick(f.get("scope"), Set.of("mine", "shared", "all"), "all");
        String view = pick(f.get("view"), Set.of("active", "archived", "deleted", "all"), "active");
        if ("deleted".equals(view)) scope = "mine";                       // only your own Recently deleted
        MapSqlParameterSource p = base(v);
        StringBuilder where = new StringBuilder("s.app_client_id = :cid AND ").append(accessSql(v, scope));
        switch (view) {
            case "deleted" -> where.append(" AND s.deleted_at IS NOT NULL");
            case "archived" -> where.append(" AND s.deleted_at IS NULL AND s.status = 'ARCHIVED'");
            case "all" -> where.append(" AND s.deleted_at IS NULL");
            default -> where.append(" AND s.deleted_at IS NULL AND s.status <> 'ARCHIVED'");
        }
        String status = upper(f.get("status"));
        if (!status.isEmpty()) {
            if (!Set.of("DRAFT", "READY", "PREACHED", "ARCHIVED").contains(status)) throw PastorException.bad("Unknown status.");
            where.append(" AND s.status = :status");
            p.addValue("status", status);
        }
        Long seriesId = SermonService.longOrNull(f.get("seriesId"));
        if (seriesId != null) { where.append(" AND s.series_id = :series"); p.addValue("series", seriesId); }
        Long tagId = SermonService.longOrNull(f.get("tagId"));
        if (tagId != null) {
            where.append(" AND EXISTS (SELECT 1 FROM pc_sermon_tag st WHERE st.app_client_id = :cid AND st.sermon_id = s.id AND st.tag_id = :tag)");
            p.addValue("tag", tagId);
        }
        Integer bookNo = SermonService.intOrNull(f.get("bookNo"), "Book");
        if (bookNo != null) {
            if (BibleBooks.name(bookNo).isEmpty()) throw PastorException.bad("Unknown book.");
            where.append(" AND EXISTS (SELECT 1 FROM pc_sermon_ref r WHERE r.app_client_id = :cid AND r.sermon_id = s.id AND r.book_no = :book)");
            p.addValue("book", bookNo);
        }
        if ("true".equalsIgnoreCase(f.get("favorite")) || "1".equals(f.get("favorite"))) {
            where.append(" AND s.owner_login_id = :me AND s.favorite = TRUE");
        }
        LocalDate from = SermonService.dateOrNull(f.get("from"), "From date");
        LocalDate to = SermonService.dateOrNull(f.get("to"), "To date");
        if (from != null) { where.append(" AND s.preach_date >= :from"); p.addValue("from", Date.valueOf(from)); }
        if (to != null) { where.append(" AND s.preach_date <= :to"); p.addValue("to", Date.valueOf(to)); }
        String q = SermonService.str(f.get("q"));
        if (q.length() > 200) throw PastorException.bad("The search text is too long.");
        if (!q.isEmpty()) {
            where.append(" AND (LOWER(s.title) LIKE :q ESCAPE '!' OR LOWER(COALESCE(s.subject, '')) LIKE :q ESCAPE '!'"
                       + " OR LOWER(COALESCE(s.main_ref, '')) LIKE :q ESCAPE '!')");
            p.addValue("q", "%" + likeEscape(q.toLowerCase(Locale.ROOT)) + "%");
        }
        String order = switch (pick(f.get("sort"), Set.of("updated", "preach", "title", "created"), "updated")) {
            case "preach" -> "CASE WHEN s.preach_date IS NULL THEN 1 ELSE 0 END, s.preach_date DESC, s.id DESC";
            case "title" -> "LOWER(s.title) ASC, s.id ASC";
            case "created" -> "s.created_at DESC, s.id DESC";
            default -> "s.updated_at DESC, s.id DESC";
        };
        int limit = clamp(SermonService.intOrNull(f.get("limit"), "Limit"), 1, PAGE_MAX, 25);
        int offset = clamp(SermonService.intOrNull(f.get("offset"), "Offset"), 0, 1_000_000, 0);
        p.addValue("lim", limit + 1).addValue("off", offset);

        String sql = "SELECT s.id, s.title, s.subject, s.main_ref, s.status, s.visibility, s.preach_date, s.updated_at,"
                + " s.favorite, s.owner_login_id, s.owner_name, s.series_id, s.deleted_at, ser.name AS series_name"
                + " FROM pc_sermon s LEFT JOIN pc_series ser ON ser.id = s.series_id AND ser.app_client_id = s.app_client_id"
                + " WHERE " + where + " ORDER BY " + order + " LIMIT :lim OFFSET :off";
        List<Map<String, Object>> rows = new ArrayList<>(jdbc.query(sql, p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            long owner = rs.getLong("owner_login_id");
            boolean mine = owner == v.loginId();
            m.put("id", rs.getLong("id"));
            m.put("title", rs.getString("title"));
            m.put("subject", rs.getString("subject"));
            m.put("mainRef", rs.getString("main_ref"));
            m.put("status", rs.getString("status"));
            m.put("visibility", rs.getString("visibility"));
            m.put("preachDate", date(rs.getDate("preach_date")));
            m.put("updatedAt", ts(rs.getTimestamp("updated_at")));
            m.put("favorite", mine && rs.getBoolean("favorite"));
            m.put("seriesName", rs.getString("series_name"));
            m.put("mine", mine);
            if (!mine) m.put("ownerName", rs.getString("owner_name"));
            m.put("deletedAt", ts(rs.getTimestamp("deleted_at")));
            return m;
        }));
        boolean more = rows.size() > limit;
        if (more) rows = new ArrayList<>(rows.subList(0, limit));
        attachTags(v, rows);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("hasMore", more);
        out.put("offset", offset);
        if (offset == 0) {
            Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon s WHERE " + where, p, Integer.class);
            out.put("total", total == null ? 0 : total);
        }
        return out;
    }

    private void attachTags(PastorViewer v, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return;
        List<Long> ids = rows.stream().map(r -> (Long) r.get("id")).toList();
        Map<Long, List<String>> byId = new HashMap<>();
        jdbc.query("SELECT st.sermon_id, t.name FROM pc_sermon_tag st JOIN pc_tag t ON t.id = st.tag_id AND t.app_client_id = st.app_client_id"
                        + " WHERE st.app_client_id = :cid AND st.sermon_id IN (:ids) ORDER BY LOWER(t.name)",
                new MapSqlParameterSource("cid", v.clientId()).addValue("ids", ids),
                rs -> { byId.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(rs.getString(2)); });
        for (Map<String, Object> r : rows) r.put("tags", byId.getOrDefault((Long) r.get("id"), List.of()));
    }

    /* ═══ search ═════════════════════════════════════════════════════════════ */

    /**
     * Searches the sermons the viewer may read.
     *
     * @param mode keyword (words in titles and text), concept (the word plus related words and passages
     *             from the curated concept list) or reference ("John 3:16" — sermons preaching from it)
     */
    public Map<String, Object> search(PastorViewer v, String query, String mode, String scope) {
        String q = SermonService.str(query);
        if (q.isEmpty()) throw PastorException.bad("Type something to search for.");
        if (q.length() > 200) throw PastorException.bad("The search text is too long.");
        mode = pick(mode, Set.of("keyword", "concept", "reference"), "keyword");
        scope = pick(scope, Set.of("mine", "shared", "all"), "all");

        List<String> stems;
        List<BibleBooks.Ref> passages = new ArrayList<>();
        List<String> themes = List.of();
        String note = null;
        if ("reference".equals(mode)) {
            BibleBooks.Ref r = BibleBooks.parse(q);
            if (r == null) throw PastorException.bad("“" + q + "” is not a Bible reference I recognise. Try “John 3:16” or “Psalm 23”.");
            passages.add(r);
            stems = List.of();
        } else if ("concept".equals(mode)) {
            ConceptCatalog.Expansion e = concepts.expand(q);
            stems = e.stems();
            passages.addAll(e.passages());
            themes = e.themes();
            if (e.isEmpty()) note = "No theme in the concept list matched — showing results for your words only.";
            BibleBooks.Ref asRef = BibleBooks.parse(q);
            if (asRef != null) passages.add(asRef);
        } else {
            stems = TextStem.terms(q);
            BibleBooks.Ref asRef = BibleBooks.parse(q);
            if (asRef != null) passages.add(asRef);
        }
        if (stems.isEmpty() && passages.isEmpty()) throw PastorException.bad("Those words are too common to search for. Try a more specific word.");
        if (stems.size() > 40) stems = stems.subList(0, 40);

        Map<Long, Hit> hits = new LinkedHashMap<>();
        if (!stems.isEmpty()) {
            matchSermonFields(v, scope, stems, hits);
            matchSections(v, scope, stems, hits);
        }
        if (!passages.isEmpty()) matchRefs(v, scope, passages, hits);

        List<Hit> ranked = new ArrayList<>(hits.values());
        ranked.sort(Comparator.comparingDouble((Hit h) -> -h.score).thenComparing(h -> -h.id));
        if (ranked.size() > SEARCH_RESULTS) ranked = ranked.subList(0, SEARCH_RESULTS);
        double best = ranked.isEmpty() ? 1 : Math.max(1, ranked.get(0).score);
        List<Long> ids = ranked.stream().map(h -> h.id).toList();
        Map<Long, List<String>> refLabels = refLabels(v, ids);
        List<Map<String, Object>> results = new ArrayList<>();
        for (Hit h : ranked) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.id);
            m.put("title", h.title);
            m.put("mainRef", h.mainRef);
            m.put("status", h.status);
            m.put("preachDate", h.preachDate);
            m.put("mine", h.mine);
            if (!h.mine) m.put("ownerName", h.ownerName);
            m.put("score", (int) Math.round(100.0 * h.score / best));
            m.put("excerpt", h.excerpt);
            m.put("excerptSection", h.excerptSection);
            m.put("matchedTerms", new ArrayList<>(h.terms));
            m.put("matchedRefs", new ArrayList<>(h.refs));
            m.put("refs", refLabels.getOrDefault(h.id, List.of()));
            results.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("query", q);
        out.put("terms", stems);
        out.put("passages", passages.stream().map(BibleBooks.Ref::label).toList());
        out.put("themes", themes);
        if (note != null) out.put("note", note);
        out.put("results", results);
        return out;
    }

    /** One sermon's search result being built. */
    static final class Hit {
        final long id;
        String title, mainRef, status, preachDate, ownerName, excerpt, excerptSection;
        boolean mine;
        double score;
        double excerptScore = -1;
        final Set<String> terms = new LinkedHashSet<>();
        final Set<String> refs = new LinkedHashSet<>();

        Hit(long id) { this.id = id; }
    }

    private Hit hit(Map<Long, Hit> hits, java.sql.ResultSet rs, PastorViewer v) throws java.sql.SQLException {
        long id = rs.getLong("id");
        Hit h = hits.get(id);
        if (h == null) {
            h = new Hit(id);
            h.title = rs.getString("title");
            h.mainRef = rs.getString("main_ref");
            h.status = rs.getString("status");
            h.preachDate = date(rs.getDate("preach_date"));
            h.mine = rs.getLong("owner_login_id") == v.loginId();
            h.ownerName = rs.getString("owner_name");
            hits.put(id, h);
        }
        return h;
    }

    private static final String SERMON_COLS = "s.id, s.title, s.main_ref, s.status, s.preach_date, s.owner_login_id, s.owner_name";

    private void matchSermonFields(PastorViewer v, String scope, List<String> stems, Map<Long, Hit> hits) {
        MapSqlParameterSource p = base(v);
        List<String> ors = new ArrayList<>();
        for (int i = 0; i < stems.size(); i++) {
            p.addValue("t" + i, "%" + likeEscape(stems.get(i)) + "%");
            ors.add("LOWER(s.title) LIKE :t" + i + " ESCAPE '!' OR LOWER(COALESCE(s.subject, '')) LIKE :t" + i + " ESCAPE '!'");
        }
        String sql = "SELECT " + SERMON_COLS + ", s.subject FROM pc_sermon s WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND "
                + accessSql(v, scope) + " AND (" + String.join(" OR ", ors) + ") LIMIT " + SEARCH_ROW_CAP;
        jdbc.query(sql, p, rs -> {
            Hit h = hit(hits, rs, v);
            String text = (h.title + " " + nz(rs.getString("subject"))).toLowerCase(Locale.ROOT);
            for (String t : stems) {
                int n = count(text, t);
                if (n > 0) { h.score += 5.0 * Math.min(n, 3); h.terms.add(t); }
            }
        });
    }

    private void matchSections(PastorViewer v, String scope, List<String> stems, Map<Long, Hit> hits) {
        MapSqlParameterSource p = base(v);
        List<String> ors = new ArrayList<>();
        for (int i = 0; i < stems.size(); i++) {
            p.addValue("t" + i, "%" + likeEscape(stems.get(i)) + "%");
            ors.add("LOWER(COALESCE(sec.body_text, '')) LIKE :t" + i + " ESCAPE '!' OR LOWER(COALESCE(sec.title, '')) LIKE :t" + i + " ESCAPE '!'");
        }
        String sql = "SELECT " + SERMON_COLS + ", sec.kind, sec.title AS sec_title, sec.body_text"
                + " FROM pc_sermon_section sec JOIN pc_sermon s ON s.id = sec.sermon_id AND s.app_client_id = sec.app_client_id"
                + " WHERE sec.app_client_id = :cid AND s.deleted_at IS NULL AND " + accessSql(v, scope)
                + " AND (sec.kind <> 'NOTES' OR s.owner_login_id = :me)"          // another login's private notes never match
                + " AND (" + String.join(" OR ", ors) + ") LIMIT " + SEARCH_ROW_CAP;
        jdbc.query(sql, p, rs -> {
            Hit h = hit(hits, rs, v);
            String body = nz(rs.getString("body_text"));
            String secTitle = nz(rs.getString("sec_title"));
            String lowerBody = body.toLowerCase(Locale.ROOT);
            String lowerTitle = secTitle.toLowerCase(Locale.ROOT);
            double local = 0;
            int firstAt = -1;
            for (String t : stems) {
                int n = count(lowerBody, t);
                int nt = count(lowerTitle, t);
                if (n + nt > 0) {
                    h.terms.add(t);
                    local += Math.min(n, 5) + 2.0 * Math.min(nt, 2);
                    int at = lowerBody.indexOf(t);
                    if (at >= 0 && (firstAt < 0 || at < firstAt)) firstAt = at;
                }
            }
            h.score += local;
            if (local > h.excerptScore) {
                h.excerptScore = local;
                h.excerpt = excerpt(body, firstAt);
                h.excerptSection = secTitle.isEmpty() ? kindLabel(rs.getString("kind")) : secTitle;
            }
        });
    }

    private void matchRefs(PastorViewer v, String scope, List<BibleBooks.Ref> passages, Map<Long, Hit> hits) {
        MapSqlParameterSource p = base(v);
        List<String> ors = new ArrayList<>();
        for (int i = 0; i < passages.size() && i < 60; i++) {
            p.addValue("b" + i, passages.get(i).bookNo()).addValue("c" + i, passages.get(i).chapter());
            ors.add("(r.book_no = :b" + i + " AND r.chapter = :c" + i + ")");
        }
        String sql = "SELECT " + SERMON_COLS + ", r.book_no, r.chapter, r.verse_from, r.verse_to, r.ref_role"
                + " FROM pc_sermon_ref r JOIN pc_sermon s ON s.id = r.sermon_id AND s.app_client_id = r.app_client_id"
                + " WHERE r.app_client_id = :cid AND s.deleted_at IS NULL AND " + accessSql(v, scope)
                + " AND (" + String.join(" OR ", ors) + ") LIMIT " + SEARCH_ROW_CAP;
        jdbc.query(sql, p, rs -> {
            BibleBooks.Ref row = BibleBooks.of(rs.getInt("book_no"), rs.getInt("chapter"),
                    (Integer) rs.getObject("verse_from", Integer.class), (Integer) rs.getObject("verse_to", Integer.class));
            if (row == null) return;
            for (BibleBooks.Ref want : passages) {
                if (!row.overlaps(want)) continue;
                Hit h = hit(hits, rs, v);
                if (h.refs.add(row.label())) h.score += "MAIN".equals(rs.getString("ref_role")) ? 12 : 6;
                break;
            }
        });
    }

    private Map<Long, List<String>> refLabels(PastorViewer v, List<Long> ids) {
        Map<Long, List<String>> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.query("SELECT r.sermon_id, r.book_no, r.chapter, r.verse_from, r.verse_to FROM pc_sermon_ref r"
                        + " WHERE r.app_client_id = :cid AND r.sermon_id IN (:ids) ORDER BY r.id",
                new MapSqlParameterSource("cid", v.clientId()).addValue("ids", ids), rs -> {
                    BibleBooks.Ref r = BibleBooks.of(rs.getInt("book_no"), rs.getInt("chapter"),
                            (Integer) rs.getObject("verse_from", Integer.class), (Integer) rs.getObject("verse_to", Integer.class));
                    if (r != null) out.computeIfAbsent(rs.getLong("sermon_id"), k -> new ArrayList<>()).add(r.label());
                });
        return out;
    }

    /* ═══ compare ════════════════════════════════════════════════════════════ */

    /**
     * Two sermons side by side, as plain text per section. Each must be readable by the viewer;
     * another login's private notes are left out.
     */
    public Map<String, Object> compare(PastorViewer v, Long a, Long b) {
        if (a == null || b == null) throw PastorException.bad("Choose two sermons to compare.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("a", compareSide(v, a));
        out.put("b", compareSide(v, b));
        return out;
    }

    private Map<String, Object> compareSide(PastorViewer v, Long id) {
        MapSqlParameterSource p = base(v).addValue("id", id);
        List<Map<String, Object>> head = jdbc.query("SELECT " + SERMON_COLS + ", s.subject FROM pc_sermon s"
                + " WHERE s.app_client_id = :cid AND s.id = :id AND s.deleted_at IS NULL AND " + accessSql(v, "all"), p, (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("title", rs.getString("title"));
                    m.put("subject", rs.getString("subject"));
                    m.put("mainRef", rs.getString("main_ref"));
                    m.put("status", rs.getString("status"));
                    m.put("preachDate", date(rs.getDate("preach_date")));
                    boolean mine = rs.getLong("owner_login_id") == v.loginId();
                    m.put("mine", mine);
                    if (!mine) m.put("ownerName", rs.getString("owner_name"));
                    return m;
                });
        if (head.isEmpty()) throw PastorException.notFound();
        Map<String, Object> side = head.get(0);
        side.put("sections", jdbc.query("SELECT sec.kind, sec.title, sec.body_text FROM pc_sermon_section sec"
                        + " JOIN pc_sermon s ON s.id = sec.sermon_id AND s.app_client_id = sec.app_client_id"
                        + " WHERE sec.app_client_id = :cid AND sec.sermon_id = :id AND (sec.kind <> 'NOTES' OR s.owner_login_id = :me)"
                        + " ORDER BY sec.sort_order, sec.id", p, (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kind", rs.getString("kind"));
                    m.put("title", rs.getString("title"));
                    m.put("text", nz(rs.getString("body_text")));
                    return m;
                }));
        side.put("refs", refLabels(v, List.of(id)).getOrDefault(id, List.of()));
        return side;
    }

    /* ═══ helpers ════════════════════════════════════════════════════════════ */

    private static MapSqlParameterSource base(PastorViewer v) {
        return new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId());
    }

    static String likeEscape(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    static int count(String haystack, String needle) {
        if (needle.isEmpty()) return 0;
        int n = 0, at = 0;
        while ((at = haystack.indexOf(needle, at)) >= 0) { n++; at += needle.length(); }
        return n;
    }

    /** About 240 characters around the first match, cut at word boundaries. */
    static String excerpt(String text, int at) {
        String t = text.replaceAll("\\s+", " ").trim();
        if (t.length() <= 240) return t;
        int centre = Math.max(0, Math.min(at < 0 ? 0 : at, t.length()));
        int start = Math.max(0, centre - 90);
        int end = Math.min(t.length(), start + 240);
        if (start > 0) { int sp = t.indexOf(' ', start); if (sp > 0 && sp < centre) start = sp + 1; }
        if (end < t.length()) { int sp = t.lastIndexOf(' ', end); if (sp > start) end = sp; }
        return (start > 0 ? "… " : "") + t.substring(start, end) + (end < t.length() ? " …" : "");
    }

    static String kindLabel(String kind) {
        if (kind == null || kind.isEmpty()) return "";
        String k = kind.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(k.charAt(0)) + k.substring(1);
    }

    private static String pick(String v, Set<String> allowed, String dflt) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        return allowed.contains(s) ? s : dflt;
    }

    private static String upper(String s) { return s == null ? "" : s.trim().toUpperCase(Locale.ROOT); }

    private static String nz(String s) { return s == null ? "" : s; }

    private static int clamp(Integer v, int min, int max, int dflt) {
        if (v == null) return dflt;
        return Math.max(min, Math.min(max, v));
    }

    private static String date(Date d) { return d == null ? null : d.toLocalDate().toString(); }

    private static String ts(Timestamp t) { return t == null ? null : t.toLocalDateTime().toString(); }

}
