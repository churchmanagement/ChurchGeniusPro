package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.TextStem;
import com.churchgeniuspro.service.OpenAiVoiceService;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Private documents for questions and answers (Pastor's Corner Phase G). A pastor uploads a book
 * or article they legally own (PDF, Word or text, up to 15 MB); its text is split into pages and
 * chunks that are private to that login — never shown to anyone else, including the church login.
 * Answers quote only those chunks and cite "[n]" with document title and page. Without OpenAI the
 * best-matching passages are listed instead of an answer.
 */
@Service
public class PastorDocumentService {

    public static final long MAX_BYTES = 15L * 1024 * 1024;
    static final int MAX_DOCS = 100;
    static final int MAX_PAGES = 2000;
    static final int CHUNK_CHARS = 1200;
    static final Set<String> TYPES = Set.of("pdf", "docx", "txt");

    private final NamedParameterJdbcTemplate jdbc;
    private final OpenAiVoiceService openAi;

    public PastorDocumentService(NamedParameterJdbcTemplate jdbc, OpenAiVoiceService openAi) {
        this.jdbc = jdbc;
        this.openAi = openAi;
    }

    private static MapSqlParameterSource p(PastorViewer v) {
        return new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId());
    }

    public List<Map<String, Object>> list(PastorViewer v) {
        return jdbc.query("SELECT id, title, file_name, size_bytes, page_count, status, created_at FROM pc_document"
                        + " WHERE app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL ORDER BY created_at DESC, id DESC",
                p(v), (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("title", rs.getString(2));
                    m.put("fileName", rs.getString(3));
                    m.put("sizeBytes", rs.getLong(4));
                    m.put("pageCount", rs.getInt(5));
                    m.put("status", rs.getString(6));
                    m.put("createdAt", String.valueOf(rs.getTimestamp(7)));
                    return m;
                });
    }

    /** Stores the file, extracts page text and builds chunks (embedded when OpenAI is available). */
    public Map<String, Object> upload(PastorViewer v, String title, String fileName, String contentType, byte[] data, boolean rightsConfirmed) {
        if (!rightsConfirmed) throw PastorException.bad("Please confirm that you own or have the right to use this document.");
        if (data == null || data.length == 0) throw PastorException.bad("Choose a file to upload.");
        if (data.length > MAX_BYTES) throw PastorException.bad("The file is larger than 15 MB.");
        String name = fileName == null ? "document" : fileName.replaceAll("[\\\\/\\r\\n]", "_");
        if (name.length() > 300) name = name.substring(0, 300);
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!TYPES.contains(ext)) throw PastorException.bad("Upload a PDF, Word (.docx) or text (.txt) file.");
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pc_document WHERE app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL", p(v), Integer.class);
        if (n != null && n >= MAX_DOCS) throw PastorException.bad("You can keep at most " + MAX_DOCS + " documents. Delete one first.");
        List<String> pages = extract(ext, data);
        if (pages.stream().allMatch(String::isBlank)) throw PastorException.bad("No text could be read from this file. Scanned (image-only) PDFs are not supported.");
        String t = title == null || title.isBlank() ? name.replaceAll("\\.[^.]+$", "") : title.trim();
        if (t.length() > 300) t = t.substring(0, 300);

        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update("INSERT INTO pc_document (app_client_id, owner_login_id, title, file_name, content_type, size_bytes, page_count, status, file_data, created_at)"
                        + " VALUES (:cid, :me, :t, :fn, :ct, :sz, :pc, 'PROCESSING', :data, CURRENT_TIMESTAMP)",
                p(v).addValue("t", t).addValue("fn", name).addValue("ct", contentType == null ? "" : contentType.length() > 120 ? contentType.substring(0, 120) : contentType)
                        .addValue("sz", (long) data.length).addValue("pc", pages.size()).addValue("data", data), kh, new String[]{"id"});
        long docId = Objects.requireNonNull(kh.getKey()).longValue();

        List<Object[]> chunks = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            String pageText = pages.get(i);
            jdbc.update("INSERT INTO pc_doc_page (app_client_id, document_id, page_no, text) VALUES (:cid, :d, :pg, :tx)",
                    p(v).addValue("d", docId).addValue("pg", i + 1).addValue("tx", pageText));
            for (String c : SermonEmbeddingService.splitTo(pageText, CHUNK_CHARS)) chunks.add(new Object[]{i + 1, c});
        }
        float[][] vecs = null;
        if (openAi.isEnabled() && !chunks.isEmpty()) {
            vecs = new float[chunks.size()][];
            for (int from = 0; from < chunks.size(); from += 64) {
                List<String> batch = chunks.subList(from, Math.min(chunks.size(), from + 64)).stream().map(c -> (String) c[1]).toList();
                float[][] got = openAi.embed(batch, SermonEmbeddingService.MODEL, SermonEmbeddingService.DIMS);
                if (got == null) { vecs = null; break; }
                System.arraycopy(got, 0, vecs, from, got.length);
            }
        }
        for (int i = 0; i < chunks.size(); i++) {
            jdbc.update("INSERT INTO pc_chunk (app_client_id, owner_login_id, source_kind, source_id, page_no, chunk_text, embedding, model, created_at)"
                            + " VALUES (:cid, :me, 'DOCUMENT', :d, :pg, :tx, :emb, :model, CURRENT_TIMESTAMP)",
                    p(v).addValue("d", docId).addValue("pg", chunks.get(i)[0]).addValue("tx", chunks.get(i)[1])
                            .addValue("emb", vecs == null ? null : SermonEmbeddingService.toBytes(vecs[i]))
                            .addValue("model", vecs == null ? null : SermonEmbeddingService.MODEL));
        }
        jdbc.update("UPDATE pc_document SET status = :s WHERE id = :d AND app_client_id = :cid", p(v).addValue("d", docId).addValue("s", vecs == null ? "KEYWORD" : "READY"));
        return Map.of("id", docId, "title", t, "pages", pages.size(), "chunks", chunks.size(), "meaningSearch", vecs != null);
    }

    static List<String> extract(String ext, byte[] data) {
        try {
            switch (ext) {
                case "pdf" -> {
                    try (PDDocument doc = Loader.loadPDF(data)) {
                        int n = Math.min(doc.getNumberOfPages(), MAX_PAGES);
                        PDFTextStripper st = new PDFTextStripper();
                        List<String> out = new ArrayList<>();
                        for (int i = 1; i <= n; i++) {
                            st.setStartPage(i);
                            st.setEndPage(i);
                            out.add(clean(st.getText(doc)));
                        }
                        return out;
                    }
                }
                case "docx" -> {
                    try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(data))) {
                        StringBuilder b = new StringBuilder();
                        for (XWPFParagraph para : doc.getParagraphs()) b.append(para.getText()).append('\n');
                        return pseudoPages(b.toString());
                    }
                }
                default -> {
                    return pseudoPages(new String(data, StandardCharsets.UTF_8));
                }
            }
        } catch (PastorException e) {
            throw e;
        } catch (Exception e) {
            throw PastorException.bad("This file could not be read. Check that it is a valid " + ext.toUpperCase(Locale.ROOT) + " file.");
        }
    }

    /** Word and text files have no pages; every ~3,000 characters counts as one "page" for citations. */
    static List<String> pseudoPages(String text) {
        String t = clean(text);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < t.length() && out.size() < MAX_PAGES; i += 3000) out.add(t.substring(i, Math.min(t.length(), i + 3000)));
        if (out.isEmpty()) out.add("");
        return out;
    }

    static String clean(String s) {
        return s == null ? "" : s.replace('\u0000', ' ').replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    public Map<String, Object> delete(PastorViewer v, long id) {
        int n = jdbc.update("UPDATE pc_document SET deleted_at = CURRENT_TIMESTAMP, file_data = NULL WHERE id = :d AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p(v).addValue("d", id));
        if (n == 0) throw new PastorException(404, "NOT_FOUND", "That document was not found.");
        jdbc.update("DELETE FROM pc_chunk WHERE app_client_id = :cid AND owner_login_id = :me AND source_kind = 'DOCUMENT' AND source_id = :d", p(v).addValue("d", id));
        jdbc.update("DELETE FROM pc_doc_page WHERE app_client_id = :cid AND document_id = :d", p(v).addValue("d", id));
        return Map.of("deleted", true);
    }

    /** Answers a question from the viewer's own documents with [n] citations (title + page). */
    public Map<String, Object> ask(PastorViewer v, String question, List<Long> docIds) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) throw PastorException.bad("Type a question.");
        if (q.length() > 500) throw PastorException.bad("The question is too long.");
        List<Map<String, Object>> top = retrieve(v, q, docIds, 6);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> sources = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            Map<String, Object> c = top.get(i);
            String tx = (String) c.get("text");
            sources.add(Map.of("n", i + 1, "documentId", c.get("documentId"), "title", c.get("title"), "page", c.get("page"),
                    "excerpt", tx.length() > 400 ? tx.substring(0, 400) + "…" : tx));
        }
        out.put("sources", sources);
        if (top.isEmpty()) {
            out.put("answer", "I couldn't find anything about that in your documents.");
            return out;
        }
        if (!openAi.isEnabled()) {
            out.put("answer", "The AI assistant is not available, so here are the passages from your documents that match best.");
            out.put("fallback", true);
            return out;
        }
        StringBuilder ctx = new StringBuilder();
        for (int i = 0; i < top.size(); i++) {
            ctx.append('[').append(i + 1).append("] (").append(top.get(i).get("title")).append(", page ").append(top.get(i).get("page")).append(")\n")
                    .append(top.get(i).get("text")).append("\n\n");
        }
        JsonNode r = openAi.chatJson("You answer a pastor's question using ONLY the numbered excerpts from documents they own. "
                + "Cite every statement with [n]. If the excerpts do not answer the question, say so plainly. Do not add outside facts. "
                + "Do not quote Bible verse text. Reply as JSON: {\"answer\": \"...\"}.", "EXCERPTS:\n" + ctx + "QUESTION: " + q, 0.2);
        if (r == null) {
            out.put("answer", "The AI assistant did not answer, so here are the passages that match best.");
            out.put("fallback", true);
            return out;
        }
        String ans = r.path("answer").asText("").trim();
        out.put("answer", ans.length() > 6000 ? ans.substring(0, 6000) : ans);
        out.put("label", "AI answer from your documents — check the cited pages.");
        return out;
    }

    /** Best chunks of the viewer's documents: by meaning when embedded, otherwise by shared words. */
    List<Map<String, Object>> retrieve(PastorViewer v, String q, List<Long> docIds, int k) {
        MapSqlParameterSource p = p(v);
        String docFilter = "";
        if (docIds != null && !docIds.isEmpty()) {
            docFilter = " AND d.id IN (:ids)";
            p.addValue("ids", docIds.size() > 50 ? docIds.subList(0, 50) : docIds);
        }
        float[][] qv = openAi.isEnabled() ? openAi.embed(List.of(q), SermonEmbeddingService.MODEL, SermonEmbeddingService.DIMS) : null;
        List<String> stems = TextStem.terms(q);
        List<Map<String, Object>> scored = new ArrayList<>();
        jdbc.query("SELECT c.source_id, c.page_no, c.chunk_text, c.embedding, d.title FROM pc_chunk c JOIN pc_document d ON d.id = c.source_id AND d.app_client_id = c.app_client_id"
                + " WHERE c.app_client_id = :cid AND c.owner_login_id = :me AND c.source_kind = 'DOCUMENT' AND d.owner_login_id = :me AND d.deleted_at IS NULL"
                + docFilter + " LIMIT 50000", p, rs -> {
            String tx = rs.getString("chunk_text");
            double score;
            float[] e = SermonEmbeddingService.fromBytes(rs.getBytes("embedding"));
            if (qv != null && e != null && e.length == qv[0].length) score = SermonEmbeddingService.cosine(qv[0], e);
            else {
                String low = tx.toLowerCase(Locale.ROOT);
                int hit = 0;
                for (String s : stems) if (low.contains(s)) hit++;
                score = stems.isEmpty() ? 0 : hit / (double) stems.size() - 0.5;
            }
            if (score <= 0.05) return;
            Map<String, Object> m = new HashMap<>();
            m.put("documentId", rs.getLong("source_id"));
            m.put("page", rs.getInt("page_no"));
            m.put("text", tx);
            m.put("title", rs.getString("title"));
            m.put("score", score);
            scored.add(m);
        });
        scored.sort((a, b) -> Double.compare((Double) b.get("score"), (Double) a.get("score")));
        return scored.size() > k ? scored.subList(0, k) : scored;
    }
}
