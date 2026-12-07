package com.churchgeniuspro.controller;

import com.churchgeniuspro.export.AccountingExportService;
import com.churchgeniuspro.export.AccountingExportWriter;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.SessionUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Accounting export (QuickBooks Online first), opened from Accounting → Report (2026-12-07).
 *
 * <p>{@code PermissionApiCatalog} requires the {@code accounting.reports} permission for
 * every method under this path (reads and the save of the account names), enforced by
 * {@code PermissionApiFilter}; each endpoint also applies the reports' own role gate
 * (SuperAdmin, Admin or Accountant; never a church-owner or member login). The church
 * is always the session's own.
 */
@RestController
@RequestMapping("/api/reports/accounting-export")
public class AccountingExportController {

    private static final Logger LOG = LoggerFactory.getLogger(AccountingExportController.class);

    private final AccountingExportService service;

    public AccountingExportController(AccountingExportService service) {
        this.service = service;
    }

    private static ResponseEntity<Map<String, Object>> gate(HttpServletRequest request) {
        if (RoleGuard.requireAccountantOrAdmin(request) != null) {
            return ResponseEntity.status(403).body(Map.of("error", "Permission denied"));
        }
        if (SessionUtil.getAppClientId(request) == null) {
            return ResponseEntity.status(401).body(Map.of("error", "Please sign in."));
        }
        return null;
    }

    private static ResponseEntity<Map<String, Object>> bad(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @GetMapping("/config")
    public ResponseEntity<?> config(@RequestParam(required = false) String format, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            AccountingExportWriter w = service.writer(format);
            Map<String, Object> out = service.mapping(SessionUtil.getAppClientId(request), w.id());
            out.put("formats", service.writers().stream().map(x -> Map.of("id", x.id(), "label", x.label())).toList());
            return ResponseEntity.ok(out);
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        }
    }

    @PostMapping("/config")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> saveConfig(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            AccountingExportWriter w = service.writer(body.get("format") instanceof String s ? s : null);
            String bank = body.get("bankAccount") instanceof String s ? s : null;
            if (bank == null || bank.isBlank()) return bad("Enter the bank account name as it appears in your accounting program.");
            service.saveMapping(SessionUtil.getAppClientId(request), w.id(), bank,
                    names(body.get("income")), names(body.get("expense")), SessionUtil.getUsername(request));
            return ResponseEntity.ok(service.mapping(SessionUtil.getAppClientId(request), w.id()));
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        }
    }

    /** {@code {"12": "Tithes", "15": ""}} → id → name; anything that is not an id is dropped. */
    private static Map<Integer, String> names(Object raw) {
        Map<Integer, String> out = new HashMap<>();
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                try {
                    out.put(Integer.valueOf(String.valueOf(e.getKey()).trim()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
                } catch (NumberFormatException ignored) { /* not one of ours */ }
            }
        }
        return out;
    }

    @GetMapping("/preview")
    public ResponseEntity<?> preview(@RequestParam String from, @RequestParam String to,
                                     @RequestParam(required = false) String mode,
                                     @RequestParam(required = false) String format, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            AccountingExportWriter w = service.writer(format);
            LocalDate[] range = AccountingExportService.range(from, to);
            AccountingExportService.Result r = service.build(SessionUtil.getAppClientId(request), w.id(), range[0], range[1], mode(mode));
            List<AccountingExportWriter.ExportFile> files = w.write(r.entries(), "preview");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", range[0].toString());
            out.put("to", range[1].toString());
            out.put("incomeCount", r.incomeCount());
            out.put("incomeTotal", r.incomeTotal());
            out.put("expenseCount", r.expenseCount());
            out.put("expenseTotal", r.expenseTotal());
            out.put("journals", r.entries().size());
            out.put("rows", r.rows());
            out.put("files", r.entries().isEmpty() ? 0 : files.size());
            out.put("balanced", r.balanced());
            out.put("defaultedAccounts", r.defaultedAccounts());
            return ResponseEntity.ok(out);
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        }
    }

    @GetMapping("/download")
    public ResponseEntity<?> download(@RequestParam String from, @RequestParam String to,
                                      @RequestParam(required = false) String mode,
                                      @RequestParam(required = false) String format, HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> denied = gate(request);
        if (denied != null) return denied;
        try {
            AccountingExportWriter w = service.writer(format);
            LocalDate[] range = AccountingExportService.range(from, to);
            AccountingExportService.Mode m = mode(mode);
            AccountingExportService.Result r = service.build(SessionUtil.getAppClientId(request), w.id(), range[0], range[1], m);
            if (r.entries().isEmpty()) return bad("There is no income or expense in that date range.");
            if (!r.balanced()) {
                // Cannot happen by construction; refusing is safer than handing over books that do not balance.
                LOG.error("Accounting export refused: unbalanced journal for a {} export", w.id());
                return ResponseEntity.status(500).body(Map.of("error", "The export could not be prepared. Please contact support."));
            }
            String base = "church-genius-pro-" + w.id().toLowerCase() + "-" + (m == AccountingExportService.Mode.DETAIL ? "detail" : "daily")
                    + "-" + range[0] + "-to-" + range[1];
            List<AccountingExportWriter.ExportFile> files = w.write(r.entries(), base);
            if (files.size() == 1) {
                AccountingExportWriter.ExportFile f = files.get(0);
                return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + f.fileName() + "\"")
                        .header(HttpHeaders.CONTENT_TYPE, f.contentType())
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .body(f.content());
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                for (AccountingExportWriter.ExportFile f : files) {
                    zip.putNextEntry(new ZipEntry(f.fileName()));
                    zip.write(f.content());
                    zip.closeEntry();
                }
            }
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + base + ".zip\"")
                    .header(HttpHeaders.CONTENT_TYPE, "application/zip")
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(bytes.toByteArray());
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage());
        } catch (java.io.IOException e) {
            LOG.error("Accounting export could not be zipped: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(500).body(Map.of("error", "The export could not be prepared. Please try again."));
        }
    }

    private static AccountingExportService.Mode mode(String raw) {
        return "DETAIL".equalsIgnoreCase(raw == null ? "" : raw.trim())
                ? AccountingExportService.Mode.DETAIL : AccountingExportService.Mode.DAILY;
    }
}
