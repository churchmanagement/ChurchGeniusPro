package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.ImportRun;
import com.churchgeniuspro.hibernate.StagingFamily;
import com.churchgeniuspro.repository.StagingFamilyRepository;
import com.churchgeniuspro.service.ImportRunService;
import com.churchgeniuspro.service.ImportRunService.ImportRunException;
import com.churchgeniuspro.util.EtlTargetSchema;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Self-service import of people and households for a church's own admins (2026-12-08).
 *
 * <p>This is a narrow front door onto the existing import engine ({@link ImportEtlController}
 * and its services) — the engine itself is not duplicated. What this class adds is the rules
 * that make it safe for a church login:
 * <ul>
 *   <li><b>Who</b>: Admin or SuperAdmin staff logins only ({@link RoleGuard#requireAdmin}).</li>
 *   <li><b>Which church</b>: always the session's church. No endpoint here reads a church id
 *       from the request, so there is nothing to tamper with.</li>
 *   <li><b>Which imports</b>: only imports a church login started ({@code createdBy} begins
 *       {@code church:}). An operator's import for the same church — which may hold income or
 *       expenses — is invisible here and answers 404.</li>
 *   <li><b>What</b>: the {@code family} (people and households) table only. Income and expenses
 *       stay with the operator tool.</li>
 *   <li><b>Never overwrite</b>: a row that matches an existing person can be skipped or
 *       imported as a new person; update and merge are not offered.</li>
 *   <li><b>No AI</b>: imports are created with AI assist off, so column matching uses the
 *       built-in name list and nothing leaves the system.</li>
 *   <li><b>Limits</b>: {@value #MAX_BYTES} bytes and {@value #MAX_ROWS} rows per file.</li>
 * </ul>
 */
@Controller
public class DataImportController {

    static final String TABLE = "family";
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    public static final int MAX_ROWS = 5000;
    static final String CHURCH_PREFIX = "church:";
    /** What a church admin may decide for a row that matches an existing person. */
    static final Set<String> ROW_ACTIONS = Set.of("SKIP", "INSERT");

    private final ImportEtlController etl;
    private final ImportRunService runs;
    private final StagingFamilyRepository stagedPeople;

    public DataImportController(ImportEtlController etl, ImportRunService runs, StagingFamilyRepository stagedPeople) {
        this.etl = etl;
        this.runs = runs;
        this.stagedPeople = stagedPeople;
    }

    @GetMapping("/data-import")
    public String page(HttpServletRequest request) {
        String deny = RoleGuard.requireAdmin(request);
        if (deny != null) return deny;
        deny = RoleGuard.requirePagePermission(request, "admin.family");
        if (deny != null) return deny;
        return "forward:/data-import.html";
    }

    // ---------------------------------------------------------------- gate

    private static Map<String, Object> err(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "error");
        m.put("message", message);
        return m;
    }

    /** The session's church after the role check, with the engine marker set; or the error to send. */
    private Object gate(HttpServletRequest request) {
        if (RoleGuard.requireAdmin(request) != null) return ResponseEntity.status(403).body(err("Importing data is available to Admin logins."));
        String clientId = SessionUtil.getAppClientId(request);
        Object username = request.getSession(false).getAttribute("username");
        if (clientId == null || clientId.isBlank() || username == null) return ResponseEntity.status(401).body(err("Please sign in."));
        request.setAttribute(ImportEtlController.CHURCH_ACTOR_ATTR, new ImportEtlController.ChurchActor(String.valueOf(username)));
        return clientId;
    }

    /** The import, if it belongs to this church and a church login started it. */
    private ImportRun ownRun(Long id, String clientId) {
        try {
            ImportRun run = runs.getRun(id, clientId);
            return run.getCreatedBy() != null && run.getCreatedBy().startsWith(CHURCH_PREFIX) ? run : null;
        } catch (ImportRunException e) {
            return null;
        }
    }

    private static ResponseEntity<Map<String, Object>> notFound() {
        return ResponseEntity.status(404).body(err("That import was not found."));
    }

    private static Map<String, String> body(String clientId, String... pairs) {
        Map<String, String> m = new HashMap<>();
        m.put("clientId", clientId);
        for (int i = 0; i + 1 < pairs.length; i += 2) if (pairs[i + 1] != null) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    private static boolean ok(ResponseEntity<Map<String, Object>> r) { return r.getStatusCode().is2xxSuccessful(); }

    // ---------------------------------------------------------------- endpoints

    /** The fields a column can be matched to, and the limits. */
    @ResponseBody
    @GetMapping("/api/data-import/fields")
    public ResponseEntity<?> fields(HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        List<Map<String, Object>> out = new ArrayList<>();
        for (EtlTargetSchema.TargetColumn c : EtlTargetSchema.columns(TABLE)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name()); m.put("label", label(c.name())); m.put("required", c.required());
            out.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "ok"); res.put("fields", out); res.put("maxRows", MAX_ROWS); res.put("maxBytes", MAX_BYTES);
        return ResponseEntity.ok(res);
    }

    public static String label(String field) {
        return switch (field) {
            case "pinCode" -> "ZIP / postal code";
            case "address1" -> "Address line 1";
            case "address2" -> "Address line 2";
            case "otherName" -> "Nickname";
            case "birthDate" -> "Birth date (one column)";
            default -> {
                String spaced = field.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
                yield Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
            }
        };
    }

    /** This church's own imports, newest first. */
    @ResponseBody
    @GetMapping("/api/data-import/runs")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> list(HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        ResponseEntity<Map<String, Object>> all = etl.listRuns((String) g, request);
        if (!ok(all)) return all;
        List<Map<String, Object>> mine = new ArrayList<>();
        for (Map<String, Object> run : (List<Map<String, Object>>) all.getBody().getOrDefault("runs", List.of())) {
            if (String.valueOf(run.get("createdBy")).startsWith(CHURCH_PREFIX)) mine.add(run);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "ok"); res.put("runs", mine);
        return ResponseEntity.ok(res);
    }

    /**
     * Step 1: upload a file. Creates the import, reads the file and suggests a field for each
     * column. {@code again=true} confirms re-uploading a file this church already uploaded.
     */
    @ResponseBody
    @PostMapping("/api/data-import/upload")
    public ResponseEntity<?> upload(@RequestParam("file") MultipartFile file,
                                    @RequestParam(required = false, defaultValue = "false") boolean again,
                                    HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (file == null || file.isEmpty()) return ResponseEntity.badRequest().body(err("Choose a file to upload."));
        if (file.getSize() > MAX_BYTES) return ResponseEntity.badRequest().body(err("That file is larger than 5 MB. Split it into smaller files."));
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (!(name.endsWith(".csv") || name.endsWith(".xlsx") || name.endsWith(".xls")))
            return ResponseEntity.badRequest().body(err("Upload a CSV or Excel file (.csv, .xlsx)."));

        ResponseEntity<Map<String, Object>> created = etl.createRun(
                body(clientId, "sourceLabel", file.getOriginalFilename(), "aiAssist", "false"), request);
        if (!ok(created)) return created;
        Long runId = ((Number) ((Map<?, ?>) created.getBody().get("run")).get("id")).longValue();

        ResponseEntity<Map<String, Object>> extracted = etl.extract(runId, clientId, "people", null, TABLE, again, file, request);
        if (!ok(extracted)) {
            discardQuietly(runId, clientId, request, "upload failed");
            return extracted;
        }
        Object rows = extracted.getBody().get("rowCount");
        if (rows instanceof Number n && n.intValue() > MAX_ROWS) {
            discardQuietly(runId, clientId, request, "over the row limit");
            return ResponseEntity.badRequest().body(err("That file has " + n.intValue() + " rows. The limit is " + MAX_ROWS + " per import; split it into smaller files."));
        }
        if (rows instanceof Number n && n.intValue() == 0) {
            discardQuietly(runId, clientId, request, "empty file");
            return ResponseEntity.badRequest().body(err("That file has no rows under its heading row."));
        }
        ResponseEntity<Map<String, Object>> suggested = etl.suggestMappings(runId, body(clientId, "targetTable", TABLE, "sourceTable", "people"), request);
        if (!ok(suggested)) return suggested;

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "ok");
        res.put("runId", runId);
        res.put("rowCount", rows);
        res.put("columns", extracted.getBody().get("profile"));
        res.put("mappings", suggested.getBody().get("mappings"));
        return ResponseEntity.ok(res);
    }

    private void discardQuietly(Long runId, String clientId, HttpServletRequest request, String reason) {
        try { etl.discard(runId, body(clientId, "reason", reason), request); } catch (RuntimeException ignored) { /* the import stays as an empty draft */ }
    }

    /** Step 2 (reload): the file's columns and the current matches. */
    @ResponseBody
    @GetMapping("/api/data-import/runs/{id}/mappings")
    public ResponseEntity<?> mappings(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        ResponseEntity<Map<String, Object>> profile = etl.profile(id, clientId, "people", request);
        ResponseEntity<Map<String, Object>> rules = etl.listMappings(id, clientId, TABLE, request);
        if (!ok(rules)) return rules;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "ok");
        res.put("columns", ok(profile) ? profile.getBody().get("profile") : List.of());
        res.put("mappings", rules.getBody().get("mappings"));
        return ResponseEntity.ok(res);
    }

    /** Step 2: match one field to a column, or to nothing. Body: {@code {field, column}}. */
    @ResponseBody
    @PutMapping("/api/data-import/runs/{id}/mappings")
    public ResponseEntity<?> match(@PathVariable Long id, @RequestBody Map<String, String> in, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        String column = in == null ? null : in.get("column");
        boolean none = column == null || column.isBlank();
        return etl.updateMapping(id, body(clientId, "targetTable", TABLE, "targetColumn", in == null ? null : in.get("field"),
                "sourceTable", "people", "sourceColumn", none ? null : column, "decision", none ? "REJECTED" : "CONFIRMED"), request);
    }

    /** Step 3: check every row with the current matches. Nothing is written to the church's records. */
    @ResponseBody
    @PostMapping("/api/data-import/runs/{id}/check")
    public ResponseEntity<?> check(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        ResponseEntity<Map<String, Object>> staged = etl.stage(id, body(clientId, "targetTable", TABLE), request);
        if (!ok(staged)) return staged;
        return etl.summary(id, clientId, TABLE, request);
    }

    @ResponseBody
    @GetMapping("/api/data-import/runs/{id}/summary")
    public ResponseEntity<?> summary(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        if (ownRun(id, (String) g) == null) return notFound();
        return etl.summary(id, (String) g, TABLE, request);
    }

    /** Step 3: the checked rows. {@code filter}: all, valid, warn, error, review, duplicates, new, skipped. */
    @ResponseBody
    @GetMapping("/api/data-import/runs/{id}/rows")
    public ResponseEntity<?> rows(@PathVariable Long id,
                                  @RequestParam(defaultValue = "all") String filter,
                                  @RequestParam(defaultValue = "50") int limit,
                                  @RequestParam(defaultValue = "0") int offset,
                                  HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        if (ownRun(id, (String) g) == null) return notFound();
        return etl.preview(id, (String) g, TABLE, filter, limit, offset, request);
    }

    /** Step 3: decide a row that matches an existing person. Body: {@code {action: SKIP | INSERT}}. */
    @ResponseBody
    @PatchMapping("/api/data-import/runs/{id}/rows/{rowId}")
    public ResponseEntity<?> decide(@PathVariable Long id, @PathVariable Long rowId, @RequestBody Map<String, String> in, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        String action = in == null || in.get("action") == null ? "" : in.get("action").trim().toUpperCase();
        if (!ROW_ACTIONS.contains(action)) return ResponseEntity.badRequest().body(err("Choose Skip or Import as new."));
        StagingFamily row = stagedPeople.findById(rowId).orElse(null);
        if (row == null || !id.equals(row.getRunId()) || !clientId.equals(row.getClientId())) return ResponseEntity.status(404).body(err("That row was not found."));
        return etl.patchRow(id, rowId, body(clientId, "targetTable", TABLE, "dedupeAction", action), request);
    }

    /** Step 3: skip every row still waiting for a decision. */
    @ResponseBody
    @PostMapping("/api/data-import/runs/{id}/skip-undecided")
    public ResponseEntity<?> skipUndecided(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        int n = 0;
        for (StagingFamily row : stagedPeople.findByRunIdAndRowStatus(id, "REVIEW")) {
            if (!clientId.equals(row.getClientId())) continue;
            if (ok(etl.patchRow(id, row.getId(), body(clientId, "targetTable", TABLE, "dedupeAction", "SKIP"), request))) n++;
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "ok"); res.put("skipped", n);
        return ResponseEntity.ok(res);
    }

    /** Step 4: import the checked rows into the church's records. */
    @ResponseBody
    @PostMapping("/api/data-import/runs/{id}/import")
    public ResponseEntity<?> load(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        String clientId = (String) g;
        if (ownRun(id, clientId) == null) return notFound();
        ResponseEntity<Map<String, Object>> approved = etl.createBatch(id, body(clientId, "targetTable", TABLE), request);
        if (!ok(approved)) return approved;
        ResponseEntity<Map<String, Object>> loaded = etl.loadRun(id, body(clientId), request);
        if (!ok(loaded)) return loaded;
        Map<String, Object> res = new LinkedHashMap<>(loaded.getBody());
        ResponseEntity<Map<String, Object>> after = etl.summary(id, clientId, TABLE, request);
        if (ok(after)) res.put("summary", after.getBody().get("summary"));
        return ResponseEntity.ok(res);
    }

    /** Undo an import: removes exactly what it added. */
    @ResponseBody
    @PostMapping("/api/data-import/runs/{id}/undo")
    public ResponseEntity<?> undo(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        if (ownRun(id, (String) g) == null) return notFound();
        return etl.rollbackRun(id, body((String) g), request);
    }

    /** Abandon an import that has not been imported yet. */
    @ResponseBody
    @PostMapping("/api/data-import/runs/{id}/discard")
    public ResponseEntity<?> discard(@PathVariable Long id, HttpServletRequest request) {
        Object g = gate(request);
        if (g instanceof ResponseEntity<?> r) return r;
        if (ownRun(id, (String) g) == null) return notFound();
        return etl.discard(id, body((String) g, "reason", "cancelled by the church"), request);
    }
}
