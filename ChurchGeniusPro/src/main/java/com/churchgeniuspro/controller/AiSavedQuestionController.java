package com.churchgeniuspro.controller;

import com.churchgeniuspro.service.AiSavedQuestionService;
import com.churchgeniuspro.service.AiSavedQuestionService.Owner;
import com.churchgeniuspro.service.AiSavedQuestionService.SavedQuestionException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Saved questions for the Genius Assistant (2026-12-08) — see {@link AiSavedQuestionService}.
 * Under {@code /api/ai-search}, so the plan's AI Assistant feature applies as it does to the
 * assistant itself. The church and the login always come from the session.
 */
@RestController
@RequestMapping("/api/ai-search/saved-questions")
public class AiSavedQuestionController {

    private final AiSavedQuestionService service;

    public AiSavedQuestionController(AiSavedQuestionService service) { this.service = service; }

    private static ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("error", "You do not have access to the AI Assistant.")); }
    private static String text(Map<String, Object> body) { Object v = body == null ? null : body.get("question"); return v == null ? null : v.toString(); }

    @GetMapping
    public ResponseEntity<?> list(HttpServletRequest req) {
        Owner o = AiSavedQuestionService.owner(req);
        if (o == null) return denied();
        return ResponseEntity.ok(Map.of("questions", service.list(o), "max", AiSavedQuestionService.MAX_PER_LOGIN, "maxLength", AiSavedQuestionService.MAX_LENGTH));
    }

    @PostMapping
    public ResponseEntity<?> save(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Owner o = AiSavedQuestionService.owner(req);
        if (o == null) return denied();
        try { return ResponseEntity.ok(service.save(o, text(body))); }
        catch (SavedQuestionException e) { return ResponseEntity.badRequest().body(Map.of("error", e.getMessage())); }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Owner o = AiSavedQuestionService.owner(req);
        if (o == null) return denied();
        try { return ResponseEntity.ok(service.update(o, id, text(body))); }
        catch (SavedQuestionException e) { return ResponseEntity.badRequest().body(Map.of("error", e.getMessage())); }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id, HttpServletRequest req) {
        Owner o = AiSavedQuestionService.owner(req);
        if (o == null) return denied();
        try { service.delete(o, id); return ResponseEntity.ok(Map.of("success", true)); }
        catch (SavedQuestionException e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
    }
}
