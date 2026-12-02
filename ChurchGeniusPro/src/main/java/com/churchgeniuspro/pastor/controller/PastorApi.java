package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Shared request wrapper for the Pastor's Corner APIs added in Phases C–G: the caller must pass
 * {@link PastorAccess#check} for at least one of {@code keys}; the viewer (church + login) comes
 * from the session; service refusals become {@code {code, error}} with their status and anything
 * unexpected becomes a 500 with a reference (never the exception text).
 */
final class PastorApi {

    private static final Logger log = LoggerFactory.getLogger(PastorApi.class);

    private PastorApi() {}

    static ResponseEntity<Map<String, Object>> run(HttpServletRequest request, Function<PastorViewer, Map<String, Object>> work, String... keys) {
        PastorAccess.Decision d = null;
        for (String k : keys) {
            PastorAccess.Decision x = PastorAccess.check(request, k);
            if (x.allowed()) { d = x; break; }
            if (d == null) d = x;
        }
        if (d == null || !d.allowed()) return PastorCornerController.refuse(d == null ? new PastorAccess.Decision(403, "Not allowed.") : d);
        PastorViewer v = PastorViewer.of(request);
        if (v == null) return PastorCornerController.refuse(new PastorAccess.Decision(401, "Please sign out and sign in again to use Pastor's Corner."));
        try {
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(work.apply(v));
        } catch (PastorException e) {
            Map<String, Object> body = new LinkedHashMap<>(e.extra());
            body.put("code", e.code());
            body.put("error", e.getMessage());
            return ResponseEntity.status(e.status()).header("Cache-Control", "no-store").body(body);
        } catch (RuntimeException e) {
            String ref = Long.toHexString(System.nanoTime() & 0xffffffffL);
            log.error("Pastor's Corner request failed ref={} ({})", ref, e.getClass().getSimpleName(), e);
            return ResponseEntity.status(500).body(Map.of("code", "ERROR", "error", "Something went wrong. Please try again.", "ref", ref));
        }
    }

    static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    static Long lng(Object o) {
        if (o == null || str(o).isEmpty()) return null;
        try { return Long.valueOf(str(o)); } catch (NumberFormatException e) { throw PastorException.bad("Invalid number."); }
    }
}
