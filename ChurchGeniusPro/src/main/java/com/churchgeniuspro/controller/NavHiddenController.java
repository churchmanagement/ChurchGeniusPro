package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.UserNavHidden;
import com.churchgeniuspro.repository.UserNavHiddenRepository;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Side-menu sections and items a staff login hides for itself (2026-12-13).
 *
 * <p>A personal display choice, kept per login so it follows the person to another device.
 * It is separate from roles and permissions and changes none of them: nothing here is read by
 * a page route or an API, so a hidden page still opens by its address and the person can show
 * it again at any time.
 *
 * <p>Staff Portal only: the church login and the staff roles. Member Portal, Kids Portal,
 * temporary-access and NTAG sessions get {@code enabled:false} and can save nothing.
 *
 * <ul>
 *   <li>{@code GET  /api/nav-hidden} — {@code {enabled, hidden:[ids]}}</li>
 *   <li>{@code POST /api/nav-hidden} — {@code {set:[ids]}} (the whole list), {@code {itemId, hidden:true|false}} or {@code {showAll:true}}</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/nav-hidden")
public class NavHiddenController {

    /** A section ({@code accounting}) or one item inside it ({@code accounting/payroll}), as shell.js names them. */
    static final Pattern ITEM_ID = Pattern.compile("^[a-z][a-z0-9-]{0,40}(/[a-z0-9][a-z0-9-]{0,50})?$");
    static final int MAX = 200;

    private final UserNavHiddenRepository repo;

    public NavHiddenController(UserNavHiddenRepository repo) { this.repo = repo; }

    /** {@code user:<username>} / {@code church:<id>} for a Staff Portal session, otherwise null. */
    public static String staffRef(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null || s.getAttribute("username") == null) return null;
        if (s.getAttribute("memberId") != null || s.getAttribute("tempAccessId") != null || s.getAttribute("ntagCredId") != null) return null;
        if (RoleGuard.isKidsPortalSession(s)) return null;
        Object church = s.getAttribute("church");
        if (Boolean.TRUE.equals(church) || "true".equalsIgnoreCase(String.valueOf(church))) {
            Object cid = s.getAttribute("clientId");
            return cid instanceof String c && !c.isBlank() ? "church:" + c : null;
        }
        Object role = s.getAttribute("role");
        if (!RolePermissionDefaults.isStaffRole(role == null ? null : role.toString())) return null;
        return "user:" + s.getAttribute("username");
    }

    private Map<String, Object> answer(String clientId, String ref) {
        List<String> ids = new ArrayList<>();
        for (UserNavHidden h : repo.findByClientIdAndUserRefOrderByIdAsc(clientId, ref)) ids.add(h.getItemId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", true); m.put("hidden", ids);
        return m;
    }

    @GetMapping
    public ResponseEntity<?> list(HttpServletRequest request) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Not authenticated"));
        String ref = staffRef(request);
        if (ref == null) return ResponseEntity.ok(Map.of("enabled", false, "hidden", List.of()));
        return ResponseEntity.ok(answer(clientId, ref));
    }

    @PostMapping
    @Transactional
    public ResponseEntity<?> save(HttpServletRequest request, @RequestBody(required = false) Map<String, Object> body) {
        String clientId = SessionUtil.getAppClientId(request);
        if (clientId == null) return ResponseEntity.status(401).body(Map.of("error", "Not authenticated"));
        String ref = staffRef(request);
        if (ref == null) return ResponseEntity.status(403).body(Map.of("error", "Hiding menu items is for Staff Portal logins."));
        List<UserNavHidden> rows = repo.findByClientIdAndUserRefOrderByIdAsc(clientId, ref);
        if (body != null && Boolean.TRUE.equals(body.get("showAll"))) {
            repo.deleteAll(rows);
            return ResponseEntity.ok(answer(clientId, ref));
        }
        // {set:[ids]} — the whole list as it should now be. What the menu sends: repeating it is harmless.
        if (body != null && body.get("set") instanceof List<?> wanted) {
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            for (Object o : wanted) {
                String id = o == null ? "" : o.toString().trim();
                if (!ITEM_ID.matcher(id).matches()) return ResponseEntity.badRequest().body(Map.of("error", "That menu item is not valid."));
                ids.add(id);
            }
            if (ids.size() > MAX) return ResponseEntity.badRequest().body(Map.of("error", "Too many hidden menu items."));
            for (UserNavHidden r : rows) if (!ids.remove(r.getItemId())) repo.delete(r);   // no longer hidden
            for (String id : ids) {                                                        // newly hidden
                UserNavHidden h = new UserNavHidden();
                h.setClientId(clientId); h.setUserRef(ref); h.setItemId(id); h.setCreatedAt(LocalDateTime.now());
                repo.save(h);
            }
            repo.flush();
            return ResponseEntity.ok(answer(clientId, ref));
        }
        Object raw = body == null ? null : body.get("itemId");
        String itemId = raw == null ? "" : raw.toString().trim();
        if (!ITEM_ID.matcher(itemId).matches()) return ResponseEntity.badRequest().body(Map.of("error", "That menu item is not valid."));
        boolean hide = !Boolean.FALSE.equals(body.get("hidden"));
        UserNavHidden existing = rows.stream().filter(r -> r.getItemId().equals(itemId)).findFirst().orElse(null);
        if (hide && existing == null) {
            if (rows.size() >= MAX) return ResponseEntity.badRequest().body(Map.of("error", "Too many hidden menu items."));
            UserNavHidden h = new UserNavHidden();
            h.setClientId(clientId); h.setUserRef(ref); h.setItemId(itemId); h.setCreatedAt(LocalDateTime.now());
            repo.save(h);
        } else if (!hide && existing != null) {
            repo.delete(existing);
        }
        return ResponseEntity.ok(answer(clientId, ref));
    }
}
