package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.service.PastorDashboardService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pastor's Corner — page route and dashboard API (Phase A, 2026-12-02).
 *
 * <p>Access: {@link PastorAccess} (opt-in permission, staff and church logins only). The plan
 * feature {@code pastorsCorner} is enforced on both paths by the subscription filter. The church
 * always comes from the session, the owner from the signed-in login.
 */
@Controller
public class PastorCornerController {

    /** Shown wherever a translation is picked or displayed (decision 3, 2026-12-02). */
    public static final String BIBLE_NOTICE =
            "Bible text: King James Version (KJV), World English Bible (WEB) and American Standard Version (ASV) — public domain.";

    private final PastorDashboardService dashboard;

    public PastorCornerController(PastorDashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/pastorsCorner")
    public String page(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, null);
        if (deny != null) return deny;
        return "forward:/pastorsCorner.html";
    }

    @GetMapping("/api/pastor/dashboard")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> dashboard(HttpServletRequest request) {
        PastorAccess.Decision d = PastorAccess.check(request, null);
        if (!d.allowed()) return refuse(d);
        String cid = PastorAccess.clientId(request);
        Long login = PastorAccess.loginId(request);
        if (cid == null || cid.isBlank() || login == null) {
            return refuse(new PastorAccess.Decision(401, "Please sign out and sign in again to use Pastor's Corner."));
        }
        boolean church = PastorAccess.isChurch(request);
        Map<String, Boolean> access = PastorAccess.access(request);
        boolean seeShared = church || Boolean.TRUE.equals(access.get(PastorAccess.SERMONS_SHARED));
        Map<String, Object> body = new LinkedHashMap<>(dashboard.dashboard(cid, login, seeShared, church));
        body.put("access", access);
        body.put("church", church);
        body.put("name", PastorAccess.displayName(request));
        body.put("bibleNotice", BIBLE_NOTICE);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(body);
    }

    static ResponseEntity<Map<String, Object>> refuse(PastorAccess.Decision d) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", d.status() == 401 ? "NOT_SIGNED_IN" : "PASTORS_CORNER_DENIED");
        body.put("error", d.message());
        return ResponseEntity.status(d.status()).body(body);
    }
}
