package com.churchgeniuspro.pastor.controller;

import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.service.BibleService;
import com.churchgeniuspro.pastor.util.BibleBooks;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pastor's Corner — Bible research (Phase D). Public-domain text only (KJV, WEB, ASV); verse text
 * always comes from the bundled database, never from AI. Needs {@code pastor.bible}; reading a
 * passage is also allowed with My Sermons so the editor can insert verse text.
 */
@Controller
public class PastorBibleController {

    private final BibleService bible;

    public PastorBibleController(BibleService bible) {
        this.bible = bible;
    }

    @GetMapping("/pastorsCorner/bible")
    public String page(HttpServletRequest request) {
        String deny = PastorAccess.pageGuard(request, PastorAccess.BIBLE);
        return deny != null ? deny : "forward:/pastorBible.html";
    }

    @GetMapping("/api/pastor/bible/status")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> status(HttpServletRequest request) {
        return PastorApi.run(request, v -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("counts", bible.status());
            m.put("books", BibleBooks.all());
            m.put("translations", List.of("KJV", "WEB", "ASV"));
            m.put("notice", PastorCornerController.BIBLE_NOTICE);
            m.put("xrefCredit", BibleService.XREF_CREDIT);
            return m;
        }, PastorAccess.BIBLE, PastorAccess.SERMONS);
    }

    @GetMapping("/api/pastor/bible/passage")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> passage(HttpServletRequest request, @RequestParam String ref,
                                                       @RequestParam(required = false) String translation) {
        return PastorApi.run(request, v -> bible.passage(ref, translation), PastorAccess.BIBLE, PastorAccess.SERMONS);
    }

    @GetMapping("/api/pastor/bible/search")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> search(HttpServletRequest request, @RequestParam String q,
                                                      @RequestParam(required = false) String translation,
                                                      @RequestParam(defaultValue = "100") int limit) {
        return PastorApi.run(request, v -> bible.search(q, translation, limit), PastorAccess.BIBLE);
    }

    @GetMapping("/api/pastor/bible/compare")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> compare(HttpServletRequest request, @RequestParam String ref,
                                                       @RequestParam(required = false) String translations) {
        List<String> trs = translations == null || translations.isBlank() ? null : Arrays.asList(translations.split(","));
        return PastorApi.run(request, v -> bible.compare(ref, trs), PastorAccess.BIBLE);
    }

    @GetMapping("/api/pastor/bible/xrefs")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> xrefs(HttpServletRequest request, @RequestParam String ref,
                                                     @RequestParam(required = false) String translation) {
        return PastorApi.run(request, v -> bible.xrefs(ref, translation), PastorAccess.BIBLE);
    }

    @GetMapping("/api/pastor/bible/favorites")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> favorites(HttpServletRequest request) {
        return PastorApi.run(request, v -> Map.of("favorites", bible.favorites(v)), PastorAccess.BIBLE);
    }

    @PostMapping("/api/pastor/bible/favorites")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> addFavorite(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return PastorApi.run(request, v -> bible.addFavorite(v, PastorApi.str(body.get("ref")),
                PastorApi.str(body.get("translation")), PastorApi.str(body.get("note"))), PastorAccess.BIBLE);
    }

    @DeleteMapping("/api/pastor/bible/favorites/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> removeFavorite(HttpServletRequest request, @PathVariable long id) {
        return PastorApi.run(request, v -> bible.removeFavorite(v, id), PastorAccess.BIBLE);
    }
}
