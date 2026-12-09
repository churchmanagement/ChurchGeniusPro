package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.AiSavedQuestion;
import com.churchgeniuspro.repository.AiSavedQuestionRepository;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saved questions for the Genius Assistant (2026-12-08): a login keeps the wording of a
 * question it asks often, puts it back in the message box later, and can change or delete it.
 *
 * <p>Private to the login: every read and write is scoped to the church AND the login that
 * saved it. Nothing here is sent to an AI provider and nothing is run — a saved question is
 * just text until the person presses Submit, when it goes through the assistant like any
 * other message.
 */
@Service
public class AiSavedQuestionService {

    public static final int MAX_PER_LOGIN = 50, MAX_LENGTH = 1000;

    public static class SavedQuestionException extends RuntimeException {
        public SavedQuestionException(String message) { super(message); }
    }

    /** The church and login a request acts for. */
    public record Owner(String clientId, String key) {}

    private final AiSavedQuestionRepository repo;

    public AiSavedQuestionService(AiSavedQuestionRepository repo) { this.repo = repo; }

    /**
     * The owner when this session may use the Genius Assistant, else null: signed in, not a
     * Kids Portal, temporary or NTAG session, and allowed the AI Assistant by the same rule as
     * the assistant itself ({@link RoleGuard#requireFeature}).
     */
    public static Owner owner(HttpServletRequest req) {
        HttpSession s = req == null ? null : req.getSession(false);
        if (s == null) return null;
        String clientId = SessionUtil.getAppClientId(req);
        if (clientId == null || clientId.isBlank()) return null;
        if (RoleGuard.isKidsPortalSession(s) || s.getAttribute("tempAccessId") != null || s.getAttribute("ntagCredId") != null) return null;
        Object user = s.getAttribute("username"), member = s.getAttribute("memberId");
        String key = user != null && !user.toString().isBlank() ? user.toString() : member != null ? "m:" + member : null;
        if (key == null) return null;
        if (RoleGuard.requireFeature(req, RoleGuard.PERM_AI_ASSISTANT) != null) return null;
        return new Owner(clientId, key);
    }

    private static String clean(String text) {
        String t = text == null ? "" : text.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").trim();
        if (t.isEmpty()) throw new SavedQuestionException("Type a question first.");
        if (t.length() > MAX_LENGTH) throw new SavedQuestionException("That question is too long to save (" + MAX_LENGTH + " characters at most).");
        return t;
    }

    private static Map<String, Object> view(AiSavedQuestion q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", q.getId());
        m.put("question", q.getQuestion());
        m.put("updatedAt", String.valueOf(q.getUpdatedAt() != null ? q.getUpdatedAt() : q.getCreatedAt()));
        return m;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(Owner o) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiSavedQuestion q : repo.findByAppClientIdAndOwnerKeyOrderByIdDesc(o.clientId(), o.key())) out.add(view(q));
        return out;
    }

    @Transactional
    public Map<String, Object> save(Owner o, String text) {
        String t = clean(text);
        for (AiSavedQuestion q : repo.findByAppClientIdAndOwnerKeyOrderByIdDesc(o.clientId(), o.key()))
            if (q.getQuestion().equalsIgnoreCase(t)) throw new SavedQuestionException("That question is already saved.");
        if (repo.countByAppClientIdAndOwnerKey(o.clientId(), o.key()) >= MAX_PER_LOGIN)
            throw new SavedQuestionException("You have " + MAX_PER_LOGIN + " saved questions, which is the most you can keep. Delete one first.");
        AiSavedQuestion q = new AiSavedQuestion();
        q.setAppClientId(o.clientId());
        q.setOwnerKey(o.key());
        q.setQuestion(t);
        q.setCreatedAt(LocalDateTime.now());
        return view(repo.save(q));
    }

    @Transactional
    public Map<String, Object> update(Owner o, long id, String text) {
        String t = clean(text);
        AiSavedQuestion q = repo.findByIdAndAppClientIdAndOwnerKey(id, o.clientId(), o.key())
                .orElseThrow(() -> new SavedQuestionException("That saved question was not found."));
        q.setQuestion(t);
        q.setUpdatedAt(LocalDateTime.now());
        return view(repo.save(q));
    }

    @Transactional
    public void delete(Owner o, long id) {
        AiSavedQuestion q = repo.findByIdAndAppClientIdAndOwnerKey(id, o.clientId(), o.key())
                .orElseThrow(() -> new SavedQuestionException("That saved question was not found."));
        repo.delete(q);
    }
}
