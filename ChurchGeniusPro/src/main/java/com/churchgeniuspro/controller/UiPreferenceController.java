package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.UserUiPreference;
import com.churchgeniuspro.repository.UserUiPreferenceRepository;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Small screen preferences kept per login (2026-12-23), so they follow the person to another device.
 *
 * <p>Display choices only: nothing here is read by a page route, an API or a permission check, and
 * one login's choice never affects another's (each row is church + login + key).
 *
 * <ul>
 *   <li>{@code GET  /api/ui-prefs/ga-fab} — {@code {enabled, value:{fx,fy}|null}}</li>
 *   <li>{@code POST /api/ui-prefs/ga-fab} — {@code {fx,fy}} (each 0..1) to save, or {@code {clear:true}} to go back to the default</li>
 * </ul>
 *
 * <p>{@code ga-fab} is where the login dragged the minimized Genius Assistant launcher (ai-chat.js),
 * as a share of the screen. Staff Portal logins (the church login and the staff roles) and Member
 * Portal logins are kept; temporary-access, NTAG and Kids Portal sessions get {@code enabled:false}
 * and the browser keeps their spot on that device only.
 */
@RestController
@RequestMapping("/api/ui-prefs")
public class UiPreferenceController {

    static final Set<String> KEYS = Set.of("ga-fab");

    private final UserUiPreferenceRepository repo;

    public UiPreferenceController(UserUiPreferenceRepository repo) { this.repo = repo; }

    /** {@code user:<username>} / {@code church:<id>} (Staff Portal) or {@code member:<id>} (Member Portal); otherwise null. */
    static String loginRef(HttpServletRequest request) {
        String staff = NavHiddenController.staffRef(request);
        if (staff != null) return staff;
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null || s.getAttribute("tempAccessId") != null || s.getAttribute("ntagCredId") != null) return null;
        if (RoleGuard.isKidsPortalSession(s)) return null;
        Object member = s.getAttribute("memberId");
        return member == null || String.valueOf(member).isBlank() ? null : "member:" + member;
    }

    private static Map<String, Object> answer(boolean enabled, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled); m.put("value", value);
        return m;
    }

    /** {"fx":..,"fy":..} back from the stored text, or null if it is missing or not readable. */
    private static Map<String, Object> parseFab(String json) {
        if (json == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\{\"fx\":([0-9.Ee-]+),\"fy\":([0-9.Ee-]+)\\}$").matcher(json.trim());
        if (!m.matches()) return null;
        try {
            double fx = Double.parseDouble(m.group(1)), fy = Double.parseDouble(m.group(2));
            if (!ok(fx) || !ok(fy)) return null;
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("fx", fx); v.put("fy", fy);
            return v;
        } catch (NumberFormatException e) { return null; }
    }

    private static boolean ok(double d) { return !Double.isNaN(d) && !Double.isInfinite(d) && d >= 0 && d <= 1; }

    private static Double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o instanceof String str) { try { return Double.parseDouble(str.trim()); } catch (NumberFormatException e) { return null; } }
        return null;
    }

    @GetMapping("/{key}")
    public ResponseEntity<?> get(HttpServletRequest request, @PathVariable("key") String key) {
        String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if (!KEYS.contains(k)) return ResponseEntity.status(404).body(Map.of("error", "Unknown preference."));
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Not authenticated"));
        String ref = loginRef(request);
        if (ref == null) return ResponseEntity.ok(answer(false, null));
        Object value = repo.findByClientIdAndUserRefAndPrefKey(clientId, ref, k).map(p -> (Object) parseFab(p.getPrefValue())).orElse(null);
        return ResponseEntity.ok(answer(true, value));
    }

    @PostMapping("/{key}")
    @Transactional
    public ResponseEntity<?> save(HttpServletRequest request, @PathVariable("key") String key,
                                  @RequestBody(required = false) Map<String, Object> body) {
        String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if (!KEYS.contains(k)) return ResponseEntity.status(404).body(Map.of("error", "Unknown preference."));
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Not authenticated"));
        String ref = loginRef(request);
        if (ref == null) return ResponseEntity.status(403).body(Map.of("error", "This login keeps its screen preferences on this device only."));
        UserUiPreference row = repo.findByClientIdAndUserRefAndPrefKey(clientId, ref, k).orElse(null);
        if (body != null && Boolean.TRUE.equals(body.get("clear"))) {
            if (row != null) repo.delete(row);
            return ResponseEntity.ok(answer(true, null));
        }
        Double fx = body == null ? null : num(body.get("fx")), fy = body == null ? null : num(body.get("fy"));
        if (fx == null || fy == null || !ok(fx) || !ok(fy))
            return ResponseEntity.badRequest().body(Map.of("error", "The position is not valid."));
        if (row == null) {
            row = new UserUiPreference();
            row.setClientId(clientId); row.setUserRef(ref); row.setPrefKey(k);
        }
        row.setPrefValue("{\"fx\":" + fx + ",\"fy\":" + fy + "}");
        row.setUpdatedAt(LocalDateTime.now());
        repo.save(row);
        return ResponseEntity.ok(answer(true, parseFab(row.getPrefValue())));
    }
}
