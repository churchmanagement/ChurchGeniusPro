package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.service.PastorDocumentService;
import com.churchgeniuspro.pastor.service.SermonAiService;
import com.churchgeniuspro.pastor.service.SermonEmbeddingService;
import com.churchgeniuspro.service.OpenAiUsageService;
import com.churchgeniuspro.service.OpenAiVoiceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

/**
 * Pastor's Corner — AI assistant, dictation / Voice-to-Sermon, meaning search and private
 * documents (Phases C, E and G).
 *
 * <p>Everything that sends text or audio to OpenAI lives under {@code /api/pastor/ai}, so the AI
 * guard rate-limits it, writes one {@code ai_audit_log} row (channel SERMON; never the text) and,
 * in the mobile app, asks for the data-sharing notice first. Every AI result is a draft — this
 * controller never writes into a sermon.
 */
@Controller
public class PastorAiController {

    static final long MAX_AUDIO = 25L * 1024 * 1024;

    private final SermonAiService ai;
    private final SermonEmbeddingService embeddings;
    private final PastorDocumentService documents;
    private final OpenAiVoiceService openAi;
    private final OpenAiUsageService usage;
    private final NamedParameterJdbcTemplate jdbc;

    public PastorAiController(SermonAiService ai, SermonEmbeddingService embeddings, PastorDocumentService documents,
                              OpenAiVoiceService openAi, OpenAiUsageService usage, NamedParameterJdbcTemplate jdbc) {
        this.ai = ai;
        this.embeddings = embeddings;
        this.documents = documents;
        this.openAi = openAi;
        this.usage = usage;
        this.jdbc = jdbc;
    }

    @GetMapping("/pastorsCorner/documents")
    public String documentsPage(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, PastorAccess.AI);
        return deny != null ? deny : "forward:/pastorDocuments.html";
    }

    /** Not under /api/pastor/ai: a plain lookup, not an AI call. */
    @GetMapping("/api/pastor/ai-actions")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> actions(HttpServletRequest request) {
        return PastorApi.run(request, v -> Map.of("enabled", ai.enabled(), "meaningSearch", embeddings.available(),
                "actions", SermonAiService.actionList(), "label", SermonAiService.LABEL), PastorAccess.AI, PastorAccess.SERMONS, PastorAccess.SERMONS_SHARED);
    }

    @PostMapping("/api/pastor/ai/run")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> run(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> ai.run(v, PastorApi.str(body.get("action")), PastorApi.lng(body.get("sermonId")),
                PastorApi.str(body.get("input")), PastorApi.str(body.get("selection")), PastorApi.str(body.get("extra"))), PastorAccess.AI);
    }

    @PostMapping("/api/pastor/ai/prepare")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> prepare(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> {
            Integer mins = null;
            try { if (!PastorApi.str(body.get("minutes")).isEmpty()) mins = Integer.valueOf(PastorApi.str(body.get("minutes"))); }
            catch (NumberFormatException e) { throw PastorException.bad("Minutes must be a number."); }
            return ai.prepareSunday(v, PastorApi.str(body.get("passage")), mins, PastorApi.str(body.get("audience")), PastorApi.str(body.get("notes")));
        }, PastorAccess.AI);
    }

    @PostMapping("/api/pastor/ai/chat")
    @ResponseBody
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> chat(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> {
            Object m = body.get("messages");
            List<Map<String, Object>> msgs = new ArrayList<>();
            if (m instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> mm) msgs.add((Map<String, Object>) mm);
            return ai.chat(v, msgs, PastorApi.lng(body.get("sermonId")));
        }, PastorAccess.AI);
    }

    /* ── voice ── */

    @PostMapping("/api/pastor/ai/voice/transcribe")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> transcribe(HttpServletRequest request, @RequestParam("audio") MultipartFile audio) {
        return PastorApi.run(request, v -> {
            if (!openAi.isEnabled()) throw new PastorException(503, "AI_OFF", "Dictation is not available right now.");
            if (!usage.voiceAvailable(v.clientId())) throw new PastorException(403, "VOICE_LIMIT", "Voice is turned off or the church's voice limit has been reached.");
            if (audio == null || audio.isEmpty()) throw PastorException.bad("No audio was received.");
            if (audio.getSize() > MAX_AUDIO) throw PastorException.bad("The recording is too long. Record up to about 10 minutes at a time.");
            OpenAiVoiceService.Transcription tr;
            try {
                tr = openAi.transcribe(audio.getBytes(), audio.getOriginalFilename(), audio.getContentType(),
                        "A pastor dictating a sermon. Bible books, chapters and verses may be mentioned.", "en");
            } catch (java.io.IOException e) {
                throw PastorException.bad("The audio could not be read.");
            }
            if (tr == null) throw new PastorException(502, "AI_FAILED", "Transcription failed. Please try again.");
            usage.addVoiceSeconds(v.clientId(), Math.max(0, Math.round(tr.durationSeconds())));
            return Map.of("text", tr.text() == null ? "" : tr.text(), "seconds", Math.round(tr.durationSeconds()));
        }, PastorAccess.AI);
    }

    /** Voice-to-Sermon: keeps the transcript (private) and returns an organised outline draft. */
    @PostMapping("/api/pastor/ai/voice/organize")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> organize(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> {
            String t = PastorApi.str(body.get("transcript"));
            if (t.length() > 20000) t = t.substring(0, 20000);
            Map<String, Object> out = new LinkedHashMap<>(ai.organizeTranscript(v, t));
            if (!Boolean.FALSE.equals(body.get("keep"))) {
                Long sermonId = PastorApi.lng(body.get("sermonId"));
                if (sermonId != null) {
                    Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me",
                            new MapSqlParameterSource("id", sermonId).addValue("cid", v.clientId()).addValue("me", v.loginId()), Integer.class);
                    if (own == null || own == 0) sermonId = null;
                }
                jdbc.update("INSERT INTO pc_voice_capture (app_client_id, owner_login_id, sermon_id, transcript, created_at) VALUES (:cid, :me, :s, :t, CURRENT_TIMESTAMP)",
                        new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()).addValue("s", sermonId).addValue("t", t));
                out.put("kept", true);
            }
            return out;
        }, PastorAccess.AI);
    }

    @GetMapping("/api/pastor/voice-captures")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> captures(HttpServletRequest request) {
        return PastorApi.run(request, v -> Map.of("captures", jdbc.query("SELECT id, sermon_id, transcript, created_at FROM pc_voice_capture"
                        + " WHERE app_client_id = :cid AND owner_login_id = :me ORDER BY created_at DESC, id DESC LIMIT 100",
                new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId()), (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("sermonId", rs.getObject(2));
                    m.put("transcript", rs.getString(3));
                    m.put("createdAt", String.valueOf(rs.getTimestamp(4)));
                    return m;
                })), PastorAccess.AI);
    }

    @DeleteMapping("/api/pastor/voice-captures/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> deleteCapture(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> {
            int n = jdbc.update("DELETE FROM pc_voice_capture WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me",
                    new MapSqlParameterSource("id", id).addValue("cid", v.clientId()).addValue("me", v.loginId()));
            if (n == 0) throw new PastorException(404, "NOT_FOUND", "That recording was not found.");
            return Map.of("deleted", true);
        }, PastorAccess.AI);
    }

    /* ── meaning search (Phase E) ── */

    @PostMapping("/api/pastor/ai/meaning-search")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> meaning(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> embeddings.search(v, PastorApi.str(body.get("q")), PastorApi.str(body.get("scope")), 25),
                PastorAccess.SERMONS, PastorAccess.SERMONS_SHARED);
    }

    @PostMapping("/api/pastor/ai/ask-history")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> askHistory(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> embeddings.askHistory(v, PastorApi.str(body.get("question"))), PastorAccess.SERMONS);
    }

    /* ── documents (Phase G) ── */

    @GetMapping("/api/pastor/documents")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> listDocuments(HttpServletRequest request) {
        return PastorApi.run(request, v -> Map.of("documents", documents.list(v), "maxMb", PastorDocumentService.MAX_BYTES / (1024 * 1024)), PastorAccess.AI);
    }

    @PostMapping("/api/pastor/ai/documents")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> upload(HttpServletRequest request, @RequestParam("file") MultipartFile file,
                                                      @RequestParam(required = false) String title,
                                                      @RequestParam(defaultValue = "false") boolean rights) {
        return PastorApi.run(request, v -> {
            try {
                return documents.upload(v, title, file.getOriginalFilename(), file.getContentType(), file.getBytes(), rights);
            } catch (java.io.IOException e) {
                throw PastorException.bad("The file could not be read.");
            }
        }, PastorAccess.AI);
    }

    @DeleteMapping("/api/pastor/documents/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> deleteDocument(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> documents.delete(v, id), PastorAccess.AI);
    }

    @PostMapping("/api/pastor/ai/documents/ask")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> ask(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> {
            List<Long> ids = new ArrayList<>();
            if (body.get("documentIds") instanceof List<?> l) for (Object o : l) { Long x = PastorApi.lng(o); if (x != null) ids.add(x); }
            return documents.ask(v, PastorApi.str(body.get("question")), ids);
        }, PastorAccess.AI);
    }
}
