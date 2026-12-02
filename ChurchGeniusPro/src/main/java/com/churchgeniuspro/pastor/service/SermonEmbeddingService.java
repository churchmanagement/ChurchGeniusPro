package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.SermonHtmlSanitizer;
import com.churchgeniuspro.service.OpenAiVoiceService;
import com.churchgeniuspro.service.SubscriptionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/**
 * Meaning ("semantic") search over sermons (Pastor's Corner Phase E).
 *
 * <p>Each sermon is cut into chunks (header + one per section, long sections split); each chunk is
 * embedded with OpenAI ({@code text-embedding-3-small}, 256 dimensions) and stored as float32
 * bytes in {@code pc_chunk.embedding}. Similarity is computed in Java over only the chunks of
 * sermons the viewer may read — another login's private notes are never indexed for others nor
 * searched. No pgvector / database extension is needed (deviation from the plan, recorded).
 *
 * <p>A sermon is re-indexed when {@code embedded_at} is null (every save clears it). The indexer
 * runs every 10 minutes for churches whose account and plan are active; nothing is sent when
 * OpenAI is not configured, and search then falls back to keyword search.
 */
@Service
public class SermonEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(SermonEmbeddingService.class);
    public static final String MODEL = "text-embedding-3-small";
    public static final int DIMS = 256;
    static final int CHUNK_CHARS = 1500;
    static final int MAX_SCAN = 30000;

    private final NamedParameterJdbcTemplate jdbc;
    private final OpenAiVoiceService openAi;
    private final SubscriptionService subscriptions;
    private final SermonLibraryService library;

    @Value("${pastor.embeddings.enabled:true}")
    boolean enabled = true;

    public SermonEmbeddingService(NamedParameterJdbcTemplate jdbc, OpenAiVoiceService openAi, SubscriptionService subscriptions,
                                  SermonLibraryService library) {
        this.jdbc = jdbc;
        this.openAi = openAi;
        this.subscriptions = subscriptions;
        this.library = library;
    }

    public boolean available() { return enabled && openAi.isEnabled(); }

    /* ── indexing ───────────────────────────────────────────────────────── */

    @Scheduled(fixedDelayString = "${pastor.embeddings.interval-ms:600000}", initialDelayString = "${pastor.embeddings.initial-delay-ms:120000}")
    public void indexPending() {
        if (!available()) return;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, app_client_id FROM pc_sermon WHERE deleted_at IS NULL AND embedded_at IS NULL"
                    + " ORDER BY updated_at DESC NULLS LAST LIMIT 50", Map.of());
            Map<String, Boolean> ok = new HashMap<>();
            int n = 0;
            for (Map<String, Object> r : rows) {
                String cid = String.valueOf(r.get("app_client_id"));
                boolean allowed = ok.computeIfAbsent(cid, c -> subscriptions.isAccountActive(c) && subscriptions.isFeatureEnabled(c, PastorAccess.FEATURE));
                if (!allowed) continue;
                try { if (indexSermon(cid, ((Number) r.get("id")).longValue())) n++; } catch (Exception e) {
                    log.warn("Sermon indexing failed id={} ({})", r.get("id"), e.getClass().getSimpleName());
                }
            }
            if (n > 0) log.info("Pastor's Corner: indexed {} sermon(s) for meaning search", n);
        } catch (Exception e) {
            log.warn("Pastor's Corner indexer failed ({})", e.getClass().getSimpleName());
        }
    }

    /** Re-chunks and embeds one sermon. @return false when it no longer exists or embedding failed. */
    public boolean indexSermon(String cid, long sermonId) {
        MapSqlParameterSource p = new MapSqlParameterSource("cid", cid).addValue("id", sermonId);
        List<Map<String, Object>> head = jdbc.queryForList("SELECT owner_login_id, title, COALESCE(subject,'') AS subject, COALESCE(main_ref,'') AS main_ref,"
                + " row_version FROM pc_sermon WHERE id = :id AND app_client_id = :cid AND deleted_at IS NULL", p);
        if (head.isEmpty()) return false;
        Map<String, Object> h = head.get(0);
        long owner = ((Number) h.get("owner_login_id")).longValue();
        List<Object[]> chunks = new ArrayList<>();   // [sectionId, kind, text]
        chunks.add(new Object[]{null, "HEADER", h.get("title") + ". " + h.get("subject") + " " + h.get("main_ref")});
        for (Map<String, Object> s : jdbc.queryForList("SELECT id, kind, COALESCE(title,'') AS title, COALESCE(body_text,'') AS body FROM pc_sermon_section"
                + " WHERE app_client_id = :cid AND sermon_id = :id ORDER BY sort_order, id", p)) {
            String body = String.valueOf(s.get("body")).trim();
            String title = String.valueOf(s.get("title")).trim();
            if (body.isEmpty() && title.isEmpty()) continue;
            for (String piece : split(body.isEmpty() ? title : body)) {
                chunks.add(new Object[]{((Number) s.get("id")).longValue(), String.valueOf(s.get("kind")), (title.isEmpty() ? "" : title + ": ") + piece});
            }
            if (chunks.size() >= 200) break;
        }
        List<String> texts = chunks.stream().map(c -> (String) c[2]).toList();
        float[][] vecs = openAi.embed(texts, MODEL, DIMS);
        if (vecs == null) return false;
        jdbc.update("DELETE FROM pc_chunk WHERE app_client_id = :cid AND source_kind = 'SERMON' AND source_id = :id", p);
        for (int i = 0; i < chunks.size(); i++) {
            Object[] c = chunks.get(i);
            jdbc.update("INSERT INTO pc_chunk (app_client_id, owner_login_id, source_kind, source_id, section_id, section_kind, chunk_text, embedding, model, created_at)"
                            + " VALUES (:cid, :own, 'SERMON', :id, :sec, :kind, :txt, :emb, :model, CURRENT_TIMESTAMP)",
                    new MapSqlParameterSource(p.getValues()).addValue("own", owner).addValue("sec", c[0]).addValue("kind", c[1])
                            .addValue("txt", c[2]).addValue("emb", toBytes(vecs[i])).addValue("model", MODEL));
        }
        // only mark done when nobody saved in between (every save bumps row_version and clears embedded_at)
        jdbc.update("UPDATE pc_sermon SET embedded_at = CURRENT_TIMESTAMP WHERE id = :id AND app_client_id = :cid AND row_version = :rv",
                new MapSqlParameterSource(p.getValues()).addValue("rv", ((Number) h.get("row_version")).longValue()));
        return true;
    }

    static List<String> split(String text) { return splitTo(text, CHUNK_CHARS); }

    /** Splits text into pieces of at most {@code max} characters, preferring sentence ends. */
    public static List<String> splitTo(String text, int max) {
        List<String> out = new ArrayList<>();
        String t = text.replaceAll("\\s+", " ").trim();
        while (t.length() > max) {
            int cut = t.lastIndexOf(". ", max);
            if (cut < max / 2) cut = t.lastIndexOf(' ', max);
            if (cut <= 0) cut = max;
            out.add(t.substring(0, Math.min(t.length(), cut + 1)).trim());
            t = t.substring(Math.min(t.length(), cut + 1)).trim();
        }
        if (!t.isEmpty()) out.add(t);
        return out;
    }

    /* ── search ─────────────────────────────────────────────────────────── */

    /**
     * Sermons ranked by meaning. Falls back to keyword search (and says so) when meaning search is
     * unavailable. Only sermons the viewer may read; other logins' NOTES sections are excluded.
     */
    public Map<String, Object> search(PastorViewer v, String query, String scope, int limit) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw PastorException.bad("Type something to search for.");
        if (q.length() > 300) throw PastorException.bad("The search text is too long.");
        String sc = scope == null || scope.isBlank() ? "all" : scope;
        if (!Set.of("mine", "shared", "all").contains(sc)) throw PastorException.bad("Unknown scope.");
        if (!available()) {
            Map<String, Object> r = new LinkedHashMap<>(library.search(v, q, "concept", sc));
            r.put("mode", "concept");
            r.put("fallback", true);
            r.put("note", "Meaning search is not available right now, so these are word and theme matches.");
            return r;
        }
        float[][] qv = openAi.embed(List.of(q), MODEL, DIMS);
        if (qv == null) throw new PastorException(502, "AI_FAILED", "Meaning search did not answer. Please try again or use keyword search.");
        MapSqlParameterSource p = new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId());
        Map<Long, double[]> best = new HashMap<>();          // sermonId → [score]
        Map<Long, String> excerpt = new HashMap<>();
        Map<Long, Map<String, Object>> meta = new LinkedHashMap<>();
        jdbc.query("SELECT c.source_id, c.section_kind, c.chunk_text, c.embedding, s.title, s.status, s.preach_date, s.owner_login_id, s.owner_name, s.main_ref"
                + " FROM pc_chunk c JOIN pc_sermon s ON s.id = c.source_id AND s.app_client_id = c.app_client_id"
                + " WHERE c.app_client_id = :cid AND c.source_kind = 'SERMON' AND s.deleted_at IS NULL AND " + SermonLibraryService.accessSql(v, sc)
                + " AND (c.section_kind IS NULL OR c.section_kind <> 'NOTES' OR s.owner_login_id = :me) LIMIT " + MAX_SCAN, p, rs -> {
            float[] e = fromBytes(rs.getBytes("embedding"));
            if (e == null || e.length != qv[0].length) return;
            double score = cosine(qv[0], e);
            long id = rs.getLong("source_id");
            double[] b = best.computeIfAbsent(id, k -> new double[]{-2});
            if (score > b[0]) { b[0] = score; excerpt.put(id, rs.getString("chunk_text")); }
            if (!meta.containsKey(id)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", id);
                m.put("title", rs.getString("title"));
                m.put("status", rs.getString("status"));
                Object pd = rs.getObject("preach_date");
                m.put("preachDate", pd == null ? null : String.valueOf(pd));
                m.put("mine", rs.getLong("owner_login_id") == v.loginId());
                m.put("ownerName", rs.getString("owner_name"));
                m.put("mainRef", rs.getString("main_ref"));
                meta.put(id, m);
            }
        });
        int lim = Math.max(1, Math.min(limit, 50));
        List<Map<String, Object>> results = new ArrayList<>();
        best.entrySet().stream().filter(e -> e.getValue()[0] >= 0.25)
                .sorted((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0])).limit(lim).forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>(meta.get(e.getKey()));
                    m.put("score", (int) Math.round(e.getValue()[0] * 100));
                    String ex = excerpt.get(e.getKey());
                    m.put("excerpt", ex == null ? "" : ex.length() > 240 ? ex.substring(0, 240) + "…" : ex);
                    results.add(m);
                });
        Integer pending = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon s WHERE s.app_client_id = :cid AND s.deleted_at IS NULL AND s.embedded_at IS NULL AND "
                + SermonLibraryService.accessSql(v, sc), p, Integer.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", "meaning");
        out.put("query", q);
        out.put("results", results);
        out.put("pendingIndex", pending == null ? 0 : pending);
        if (pending != null && pending > 0) out.put("note", pending + " recently changed sermon(s) are still being prepared for meaning search and may be missing.");
        return out;
    }

    /** "Have I preached on…?" — a plain answer listing matching sermons with dates (no AI wording). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> askHistory(PastorViewer v, String question) {
        Map<String, Object> r = search(v, question, "mine", 8);
        List<Map<String, Object>> res = (List<Map<String, Object>>) r.getOrDefault("results", List.of());
        String answer;
        if (res.isEmpty()) {
            answer = "I didn't find a sermon of yours on that. You may not have preached on it yet in Pastor's Corner.";
        } else {
            List<Map<String, Object>> dated = res.stream().filter(m -> m.get("preachDate") != null).toList();
            String latest = dated.stream().map(m -> (String) m.get("preachDate")).max(String::compareTo).orElse(null);
            answer = "Yes — " + res.size() + " of your sermons look related" + (latest == null ? "." : "; the most recent was preached on " + latest + ".");
        }
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("answer", answer);
        return out;
    }

    /* ── vectors ────────────────────────────────────────────────────────── */

    public static byte[] toBytes(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) b.putFloat(f);
        return b.array();
    }

    public static float[] fromBytes(byte[] b) {
        if (b == null || b.length % 4 != 0) return null;
        ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[b.length / 4];
        for (int i = 0; i < v.length; i++) v[i] = buf.getFloat();
        return v;
    }

    public static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]; }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
