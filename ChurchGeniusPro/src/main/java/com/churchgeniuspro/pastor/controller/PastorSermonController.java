package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.service.SermonLibraryService;
import com.churchgeniuspro.pastor.service.SermonService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Pastor's Corner — sermon editor and Sermon Library (Phase B, 2026-12-02).
 *
 * <p>Access ({@link PastorAccess}): reading needs My Sermons ({@code pastor.sermons}) or View
 * Shared Sermons ({@code pastor.sermons.shared}); every change needs My Sermons, and the service
 * then allows it only on the viewer's own sermons. The church comes from the session and the owner
 * from the signed-in login — never from the request. The plan feature {@code pastorsCorner} is
 * enforced by the subscription filter on both paths.
 */
@Controller
public class PastorSermonController {

    private static final Logger log = LoggerFactory.getLogger(PastorSermonController.class);

    private final SermonService sermons;
    private final SermonLibraryService library;

    public PastorSermonController(SermonService sermons, SermonLibraryService library) {
        this.sermons = sermons;
        this.library = library;
    }

    /* ── pages ───────────────────────────────────────────────────────────── */

    @GetMapping("/pastorsCorner/sermon")
    public String editorPage(HttpServletRequest request) {
        if (PastorAccess.allowed(request, PastorAccess.SERMONS_SHARED)) return "forward:/pastorSermon.html";
        String deny = PastorAccess.pageGuard(request, PastorAccess.SERMONS);
        return deny != null ? deny : "forward:/pastorSermon.html";
    }

    @GetMapping("/pastorsCorner/library")
    public String libraryPage(HttpServletRequest request) {
        if (PastorAccess.allowed(request, PastorAccess.SERMONS_SHARED)) return "forward:/pastorLibrary.html";
        String deny = PastorAccess.pageGuard(request, PastorAccess.SERMONS);
        return deny != null ? deny : "forward:/pastorLibrary.html";
    }

    /* ── API ─────────────────────────────────────────────────────────────── */

    @GetMapping("/api/pastor/meta")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> meta(HttpServletRequest request) {
        return run(request, false, v -> {
            Map<String, Object> m = new LinkedHashMap<>(sermons.meta(v));
            m.put("access", PastorAccess.access(request));
            m.put("church", v.church());
            m.put("bibleNotice", PastorCornerController.BIBLE_NOTICE);
            return m;
        });
    }

    @GetMapping("/api/pastor/sermons")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> list(HttpServletRequest request, @RequestParam Map<String, String> filters) {
        return run(request, false, v -> library.list(v, filters));
    }

    @PostMapping("/api/pastor/sermons")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> create(HttpServletRequest request, @RequestBody(required = false) Map<String, Object> body) {
        return run(request, true, v -> sermons.create(v, body == null ? Map.of() : body));
    }

    @GetMapping("/api/pastor/sermons/compare")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> compare(HttpServletRequest request,
                                                       @RequestParam(required = false) Long a, @RequestParam(required = false) Long b) {
        return run(request, false, v -> library.compare(v, a, b));
    }

    @GetMapping("/api/pastor/sermons/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> get(HttpServletRequest request, @PathVariable Long id) {
        return run(request, false, v -> sermons.get(v, id));
    }

    @PutMapping("/api/pastor/sermons/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> save(HttpServletRequest request, @PathVariable Long id, @RequestBody Map<String, Object> body) {
        return run(request, true, v -> sermons.save(v, id, body, false));
    }

    @PutMapping("/api/pastor/sermons/{id}/autosave")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> autosave(HttpServletRequest request, @PathVariable Long id, @RequestBody Map<String, Object> body) {
        return run(request, true, v -> sermons.save(v, id, body, true));
    }

    @DeleteMapping("/api/pastor/sermons/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> delete(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.delete(v, id));
    }

    @PostMapping("/api/pastor/sermons/{id}/undelete")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> undelete(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.undelete(v, id));
    }

    @PostMapping("/api/pastor/sermons/{id}/duplicate")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> duplicate(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.duplicate(v, id));
    }

    @PostMapping("/api/pastor/sermons/{id}/archive")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> archive(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.archive(v, id));
    }

    @PostMapping("/api/pastor/sermons/{id}/unarchive")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> unarchive(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.unarchive(v, id));
    }

    @PostMapping("/api/pastor/sermons/{id}/favorite")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> favorite(HttpServletRequest request, @PathVariable Long id,
                                                        @RequestBody(required = false) Map<String, Object> body) {
        boolean on = body == null || !Boolean.FALSE.equals(body.get("favorite"));
        return run(request, true, v -> sermons.favorite(v, id, on));
    }

    @GetMapping("/api/pastor/sermons/{id}/versions")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> versions(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> Map.of("versions", sermons.versions(v, id)));
    }

    @GetMapping("/api/pastor/sermons/{id}/versions/{versionId}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> version(HttpServletRequest request, @PathVariable Long id, @PathVariable Long versionId) {
        return run(request, true, v -> sermons.version(v, id, versionId));
    }

    @PostMapping("/api/pastor/sermons/{id}/versions/{versionId}/restore")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> restoreVersion(HttpServletRequest request, @PathVariable Long id, @PathVariable Long versionId) {
        return run(request, true, v -> sermons.restoreVersion(v, id, versionId));
    }

    @GetMapping("/api/pastor/search")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> search(HttpServletRequest request, @RequestParam(required = false) String q,
                                                      @RequestParam(required = false) String mode,
                                                      @RequestParam(required = false) String scope) {
        return run(request, false, v -> library.search(v, q, mode, scope));
    }

    @GetMapping("/api/pastor/recent")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> recent(HttpServletRequest request) {
        return run(request, false, v -> Map.of("recent", sermons.recent(v)));
    }

    @GetMapping("/api/pastor/series")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> seriesList(HttpServletRequest request) {
        return run(request, true, v -> Map.of("series", sermons.seriesList(v)));
    }

    @PostMapping("/api/pastor/series")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> createSeries(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return run(request, true, v -> sermons.saveSeries(v, null, body));
    }

    @PutMapping("/api/pastor/series/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> updateSeries(HttpServletRequest request, @PathVariable Long id, @RequestBody Map<String, Object> body) {
        return run(request, true, v -> sermons.saveSeries(v, id, body));
    }

    @DeleteMapping("/api/pastor/series/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> deleteSeries(HttpServletRequest request, @PathVariable Long id) {
        return run(request, true, v -> sermons.deleteSeries(v, id));
    }

    /* ── plumbing ────────────────────────────────────────────────────────── */

    /**
     * Checks access, builds the viewer and maps service refusals to JSON.
     *
     * @param write true = My Sermons required; false = My Sermons or View Shared Sermons
     */
    ResponseEntity<Map<String, Object>> run(HttpServletRequest request, boolean write,
                                            Function<PastorViewer, Map<String, Object>> work) {
        PastorAccess.Decision d = PastorAccess.check(request, PastorAccess.SERMONS);
        if (!d.allowed() && !write) {
            PastorAccess.Decision shared = PastorAccess.check(request, PastorAccess.SERMONS_SHARED);
            if (shared.allowed()) d = shared;
        }
        if (!d.allowed()) return PastorCornerController.refuse(d);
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
}
