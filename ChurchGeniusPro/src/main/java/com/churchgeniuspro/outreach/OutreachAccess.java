package com.churchgeniuspro.outreach;

import com.churchgeniuspro.service.PermissionRefresher;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import java.util.Map;

/**
 * Who may open Outreach &amp; Missions (2026-12-13) — permission key {@link #KEY}, "Outreach &amp;
 * Missions" on the Permissions screen. The same rule as the Text inbox:
 *
 * <ul>
 *   <li>The church login, SuperAdmin and Admin: allowed unless the box (or the whole General
 *       menu) was unticked for that login.</li>
 *   <li>Every other staff role: only when the box is saved as ticked for that login.</li>
 *   <li>Member Portal, Kids Portal, temporary-access and NTAG sessions: never.</li>
 * </ul>
 */
public final class OutreachAccess {

    private OutreachAccess() {}

    public static final String KEY = "general.outreach";
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The signed-in church's id when this session may use Outreach &amp; Missions, otherwise null. */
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
