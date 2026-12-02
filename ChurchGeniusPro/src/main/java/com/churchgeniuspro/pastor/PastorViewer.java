package com.churchgeniuspro.pastor;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Who is using Pastor's Corner on this request: the church (from the session, never a request
 * parameter), the owning login ({@code signup.id}), a display name, whether this is the church
 * login, and whether the login may read sermons other logins shared with church staff.
 */
public record PastorViewer(String clientId, Long loginId, String name, boolean church, boolean canShared) {

    /** Null when the session lacks the church or the login id (an old session — sign in again). */
    public static PastorViewer of(HttpServletRequest request) {
        String cid = PastorAccess.clientId(request);
        Long login = PastorAccess.loginId(request);
        if (cid == null || cid.isBlank() || login == null) return null;
        boolean church = PastorAccess.isChurch(request);
        boolean shared = church || PastorAccess.allowed(request, PastorAccess.SERMONS_SHARED);
        return new PastorViewer(cid, login, PastorAccess.displayName(request), church, shared);
    }
}
