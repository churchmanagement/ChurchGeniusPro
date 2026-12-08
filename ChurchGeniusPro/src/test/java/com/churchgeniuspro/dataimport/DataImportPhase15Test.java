package com.churchgeniuspro.dataimport;

import com.churchgeniuspro.controller.DataImportController;
import com.churchgeniuspro.controller.ImportEtlController;
import com.churchgeniuspro.hibernate.ImportRun;
import com.churchgeniuspro.hibernate.StagingFamily;
import com.churchgeniuspro.repository.StagingFamilyRepository;
import com.churchgeniuspro.service.ImportRunService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 15 (2026-12-08): the church-facing door onto the import engine. */
@DisplayName("Phase 15 — self-service people import")
class DataImportPhase15Test {

    private record Fx(DataImportController c, ImportEtlController etl, ImportRunService runs, StagingFamilyRepository rows) {}

    private static Fx fx() {
        ImportEtlController etl = mock(ImportEtlController.class);
        ImportRunService runs = mock(ImportRunService.class);
        StagingFamilyRepository rows = mock(StagingFamilyRepository.class);
        return new Fx(new DataImportController(etl, runs, rows), etl, runs, rows);
    }

    private static MockHttpServletRequest as(String cid, String role, boolean churchLogin) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", cid); s.setAttribute("clientId", cid); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        if (churchLogin) s.setAttribute("church", true);
        req.setSession(s);
        return req;
    }

    private static ImportRun run(String clientId, String createdBy) {
        ImportRun r = new ImportRun(); r.setId(5L); r.setClientId(clientId); r.setCreatedBy(createdBy); r.setStatus("PROFILED");
        return r;
    }

    @Test
    @DisplayName("only Admin and SuperAdmin staff logins get in; the engine is never reached otherwise")
    void whoGetsIn() {
        Fx x = fx();
        for (String role : List.of("User", "Accountant", "Limited", "Member")) {
            assertThat(x.c.fields(as("C1", role, false)).getStatusCode().value()).as(role).isEqualTo(403);
            assertThat(x.c.load(5L, as("C1", role, false)).getStatusCode().value()).as(role).isEqualTo(403);
            assertThat(x.c.undo(5L, as("C1", role, false)).getStatusCode().value()).as(role).isEqualTo(403);
        }
        assertThat(x.c.fields(as("C1", "Admin", true)).getStatusCode().value()).isEqualTo(403);       // the church-owner login is not a staff Admin
        assertThat(x.c.fields(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(x.etl, x.runs, x.rows);
        assertThat(x.c.fields(as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(200);
        assertThat(x.c.fields(as("C1", "SuperAdmin", false)).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("the church always comes from the session: every engine call carries it, whatever the request says")
    @SuppressWarnings("unchecked")
    void churchFromSession() {
        Fx x = fx();
        when(x.runs.getRun(5L, "C1")).thenReturn(run("C1", "church:ann"));
        when(x.etl.rollbackRun(anyLong(), any(), any())).thenReturn(ResponseEntity.ok(Map.of("status", "ok")));
        MockHttpServletRequest req = as("C1", "Admin", false);
        req.setParameter("clientId", "C2");                                    // an attempt to name another church
        x.c.undo(5L, req);
        ArgumentCaptor<Map<String, String>> body = ArgumentCaptor.forClass(Map.class);
        verify(x.etl).rollbackRun(eq(5L), body.capture(), eq(req));
        assertThat(body.getValue()).containsEntry("clientId", "C1");
        assertThat(req.getAttribute(ImportEtlController.CHURCH_ACTOR_ATTR)).isEqualTo(new ImportEtlController.ChurchActor("ann"));

        // no endpoint of this controller takes a church id
        for (Method m : DataImportController.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(m.getModifiers())) continue;
            for (var p : m.getParameters()) assertThat(p.getName()).as(m.getName()).isNotEqualToIgnoringCase("clientId");
        }
        assertThat(Files.exists(Paths.get("src/main/java/com/churchgeniuspro/controller/DataImportController.java"))).isTrue();
    }

    @Test
    @DisplayName("an import of another church, or one the operator started, answers 404 and the engine is not called")
    void onlyOwnImports() {
        Fx x = fx();
        when(x.runs.getRun(5L, "C1")).thenReturn(run("C1", "serviceadmin:1"));                        // operator's import for this church
        when(x.runs.getRun(6L, "C1")).thenThrow(new ImportRunService.ImportRunException("Run not found for tenant"));   // another church's
        for (long id : new long[] { 5L, 6L }) {
            assertThat(x.c.mappings(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.match(id, Map.of("field", "city", "column", "Town"), as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.check(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.summary(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.rows(id, "all", 50, 0, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.decide(id, 1L, Map.of("action", "SKIP"), as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.skipUndecided(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.load(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.undo(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
            assertThat(x.c.discard(id, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
        }
        verifyNoInteractions(x.etl, x.rows);
    }

    @Test
    @DisplayName("people only, AI off, Skip or Import-as-new only, and a row must belong to the import")
    @SuppressWarnings("unchecked")
    void narrowed() {
        Fx x = fx();
        when(x.runs.getRun(5L, "C1")).thenReturn(run("C1", "church:ann"));
        when(x.etl.stage(anyLong(), any(), any())).thenReturn(ResponseEntity.ok(Map.of("status", "ok")));
        when(x.etl.summary(anyLong(), any(), any(), any())).thenReturn(ResponseEntity.ok(Map.of("status", "ok")));
        x.c.check(5L, as("C1", "Admin", false));
        ArgumentCaptor<Map<String, String>> body = ArgumentCaptor.forClass(Map.class);
        verify(x.etl).stage(eq(5L), body.capture(), any());
        assertThat(body.getValue()).containsEntry("targetTable", "family");
        verify(x.etl).summary(eq(5L), eq("C1"), eq("family"), any());

        when(x.etl.createRun(any(), any())).thenReturn(ResponseEntity.status(400).body(Map.of("status", "error")));
        x.c.upload(new MockMultipartFile("file", "people.csv", "text/csv", "a,b\n1,2\n".getBytes()), false, as("C1", "Admin", false));
        ArgumentCaptor<Map<String, String>> created = ArgumentCaptor.forClass(Map.class);
        verify(x.etl).createRun(created.capture(), any());
        assertThat(created.getValue()).containsEntry("aiAssist", "false").containsEntry("clientId", "C1");
        verify(x.etl, never()).extract(anyLong(), any(), any(), any(), any(), anyBoolean(), any(), any());

        for (String bad : List.of("UPDATE", "MERGE", "delete", "")) {
            assertThat(x.c.decide(5L, 1L, Map.of("action", bad), as("C1", "Admin", false)).getStatusCode().value()).as(bad).isEqualTo(400);
        }
        StagingFamily other = new StagingFamily(); other.setRunId(99L); other.setClientId("C1");
        when(x.rows.findById(1L)).thenReturn(Optional.of(other));
        assertThat(x.c.decide(5L, 1L, Map.of("action", "skip"), as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(404);
        verify(x.etl, never()).patchRow(anyLong(), anyLong(), any(), any());
        StagingFamily mine = new StagingFamily(); mine.setRunId(5L); mine.setClientId("C1");
        when(x.rows.findById(2L)).thenReturn(Optional.of(mine));
        when(x.etl.patchRow(anyLong(), anyLong(), any(), any())).thenReturn(ResponseEntity.ok(Map.of("status", "ok")));
        assertThat(x.c.decide(5L, 2L, Map.of("action", "insert"), as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("upload limits and file types are refused before the engine is touched")
    void limits() {
        Fx x = fx();
        assertThat(x.c.upload(new MockMultipartFile("file", "p.pdf", "application/pdf", new byte[] { 1 }), false, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(400);
        assertThat(x.c.upload(new MockMultipartFile("file", "p.json", "application/json", "[]".getBytes()), false, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(400);
        assertThat(x.c.upload(new MockMultipartFile("file", "p.csv", "text/csv", new byte[0]), false, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(400);
        assertThat(x.c.upload(new MockMultipartFile("file", "p.csv", "text/csv", new byte[(int) DataImportController.MAX_BYTES + 1]), false, as("C1", "Admin", false)).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(x.etl);
    }

    @Test
    @DisplayName("the operator tool is as closed as before: a church session is not a service admin, and the marker is a request attribute only")
    void operatorToolUnchanged() throws Exception {
        String etl = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/ImportEtlController.java"));
        assertThat(etl).contains("request.getAttribute(CHURCH_ACTOR_ATTR) instanceof ChurchActor")
                .contains("s.getAttribute(\"serviceAdminId\")")
                .doesNotContain("getParameter(CHURCH_ACTOR_ATTR)").doesNotContain("getHeader(CHURCH_ACTOR_ATTR)")
                .doesNotContain("\"serviceadmin:\" + admin,").contains("@RequestMapping(\"/api/serviceadmin/etl\")");
        // the marker is set in exactly one place: the church door, after its own role check
        String door = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/DataImportController.java"));
        assertThat(door.split("CHURCH_ACTOR_ATTR", -1).length - 1).isEqualTo(1);
        assertThat(door.indexOf("RoleGuard.requireAdmin(request) != null")).isLessThan(door.indexOf("request.setAttribute(ImportEtlController.CHURCH_ACTOR_ATTR"));
        try (var files = Files.walk(Paths.get("src/main/java"))) {
            long users = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try { return Files.readString(p).contains("CHURCH_ACTOR_ATTR"); } catch (Exception e) { return false; }
            }).count();
            assertThat(users).isEqualTo(2);                                     // the engine controller and the church door
        }
    }

    @Test
    @DisplayName("wiring: Families permission on the path, an Import link on Families for Admins, no sidebar entry, no HTML injection in the page")
    void wiring() throws Exception {
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/PermissionApiCatalog.java")))
                .contains("new Rule(\"/api/data-import\",       false, List.of(\"admin.family\"))");
        String fam = Files.readString(Paths.get("src/main/resources/static/viewFamily.html"));
        assertThat(fam).contains("id=\"familyImportLink\" href=\"/data-import\" style=\"display:none;\"").contains("r==='Admin'||r==='SuperAdmin'");
        assertThat(Files.readString(Paths.get("src/main/resources/static/shell.js"))).doesNotContain("data-import");
        String page = Files.readString(Paths.get("src/main/resources/static/data-import.html"));
        assertThat(page).doesNotContain("innerHTML").doesNotContain("clientId").contains("/api/data-import/upload").contains("Undo this import");
        assertThat(DataImportController.label("pinCode")).isEqualTo("ZIP / postal code");
        assertThat(DataImportController.label("firstName")).isEqualTo("First name");
        assertThat(DataImportController.label("birthdayMonth")).isEqualTo("Birthday month");
    }
}
