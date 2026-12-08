package com.churchgeniuspro.textinbox;

import com.churchgeniuspro.service.PermissionRefresher;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import java.util.Map;

/**
 * Who may read and answer the church's texts (2026-12-08) — permission key
 * {@link #KEY}, "Text inbox" on the Permissions screen.
 *
 * <ul>
 *   <li>The church login, SuperAdmin and Admin: allowed unless the box (or the whole General
 *       menu) was unticked for that login — on by default, like their other General pages.</li>
 *   <li>Every other staff role: only when the box is saved as ticked for that login. A login
 *       with nothing saved, or saved before this key existed, is refused.</li>
 *   <li>Member Portal, temporary-access and NTAG sessions: never.</li>
 * </ul>
 */
public final class TextInboxAccess {

    private TextInboxAccess() {}

    public static final String KEY = "general.textinbox";
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The signed-in church's id when this session may use the inbox, otherwise null. */
    public static String clientId(HttpServletRequest request) {
        HttpSession s = request == null ? null : request.getSession(false);
        if (s == null || s.getAttribute("username") == null) return null;
        if (s.getAttribute("memberId") != null || s.getAttribute("tempAccessId") != null || s.getAttribute("ntagCredId") != null) return null;
        Object cid = s.getAttribute("appClientId");
        if (cid == null || cid.toString().isBlank()) return null;
        Object role = s.getAttribute("role");
        boolean church = Boolean.TRUE.equals(s.getAttribute("church"));
        if (!church && !RolePermissionDefaults.isStaffRole(role == null ? null : role.toString())) return null;
        try { PermissionRefresher.refreshIfStale(s); } catch (Exception ignored) { /* keep the map already in the session */ }
        Object priv = s.getAttribute("privileges");
        return allowed(church, role == null ? null : role.toString(), priv == null ? null : priv.toString()) ? cid.toString() : null;
    }

    /** The rule on its own, for tests and for callers that already hold the saved map. */
    public static boolean allowed(boolean church, String role, String privilegesJson) {
        if (church) return true;
        if ("SuperAdmin".equals(role) || "Admin".equals(role)) return RoleGuard.pagePermissionAllows(privilegesJson, KEY);
        if (!RolePermissionDefaults.isStaffRole(role)) return false;
        if (privilegesJson == null || privilegesJson.isBlank()) return false;
        try {
            Map<?, ?> map = JSON.readValue(privilegesJson, Map.class);
            return Boolean.TRUE.equals(map.get(KEY)) && !Boolean.FALSE.equals(map.get("general"));
        } catch (Exception e) {
            return false;
        }
    }
}
