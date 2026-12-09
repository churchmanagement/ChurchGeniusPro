package com.churchgeniuspro.ai.guided;

import com.churchgeniuspro.controller.AiSavedQuestionController;
import com.churchgeniuspro.hibernate.AiSavedQuestion;
import com.churchgeniuspro.repository.AiSavedQuestionRepository;
import com.churchgeniuspro.service.AiSavedQuestionService;
import com.churchgeniuspro.service.AiSavedQuestionService.Owner;
import com.churchgeniuspro.service.AiSavedQuestionService.SavedQuestionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 2026-12-08: Genius Assistant — saved questions, the buttons under the message box, a blank
 * contributor for a single income, and the optional Volunteers tab on Add / Edit Event.
 */
@DisplayName("Genius Assistant saved questions, blank contributor, event Volunteers tab")
class GeniusSavedQuestionsTest {

    static final Owner ANN = new Owner("C1", "ann");

    private static AiSavedQuestion q(long id, String text) {
        AiSavedQuestion x = new AiSavedQuestion(); x.setId(id); x.setAppClientId("C1"); x.setOwnerKey("ann"); x.setQuestion(text);
        x.setCreatedAt(java.time.LocalDateTime.now());
        return x;
    }

    @Test
    @DisplayName("saving: trimmed, not empty, not too long, not a repeat, at most 50 per login")
    void save() {
        AiSavedQuestionRepository repo = mock(AiSavedQuestionRepository.class);
        AiSavedQuestionService svc = new AiSavedQuestionService(repo);
        when(repo.save(any())).thenAnswer(i -> { AiSavedQuestion x = i.getArgument(0); x.setId(9L); return x; });
        when(repo.findByAppClientIdAndOwnerKeyOrderByIdDesc("C1", "ann")).thenReturn(List.of(q(1, "Who has a birthday this week?")));
        assertThat(svc.save(ANN, "  Record an income of $500 for Sunday offerings  ")).containsEntry("question", "Record an income of $500 for Sunday offerings");
        assertThatThrownBy(() -> svc.save(ANN, "   ")).isInstanceOf(SavedQuestionException.class).hasMessageContaining("Type a question");
        assertThatThrownBy(() -> svc.save(ANN, null)).isInstanceOf(SavedQuestionException.class);
        assertThatThrownBy(() -> svc.save(ANN, "x".repeat(1001))).hasMessageContaining("too long");
        assertThatThrownBy(() -> svc.save(ANN, "who has a birthday this week?")).hasMessageContaining("already saved");
        when(repo.countByAppClientIdAndOwnerKey("C1", "ann")).thenReturn(50L);
        assertThatThrownBy(() -> svc.save(ANN, "One more")).hasMessageContaining("50");
    }

    @Test
    @DisplayName("update and delete reach only the login's own rows")
    void ownRowsOnly() {
        AiSavedQuestionRepository repo = mock(AiSavedQuestionRepository.class);
        AiSavedQuestionService svc = new AiSavedQuestionService(repo);
        when(repo.findByIdAndAppClientIdAndOwnerKey(1L, "C1", "ann")).thenReturn(Optional.of(q(1, "old")));
        when(repo.findByIdAndAppClientIdAndOwnerKey(1L, "C1", "bob")).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(svc.update(ANN, 1L, " Record an income of $200 ")).containsEntry("question", "Record an income of $200");
        Owner bob = new Owner("C1", "bob");
        assertThatThrownBy(() -> svc.update(bob, 1L, "mine now")).hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.delete(bob, 1L)).hasMessageContaining("not found");
        verify(repo, never()).delete(any());
        svc.delete(ANN, 1L);
        verify(repo).delete(any(AiSavedQuestion.class));
    }

    private static MockHttpServletRequest session(Map<String, Object> attrs) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        attrs.forEach(s::setAttribute);
        req.setSession(s);
        return req;
    }

    @Test
    @DisplayName("the owner is the session's church and login; signed-out, temporary and NTAG sessions get nothing")
    void owner() {
        assertThat(AiSavedQuestionService.owner(new MockHttpServletRequest())).isNull();
        assertThat(AiSavedQuestionService.owner(session(Map.of("appClientId", "C1", "clientId", "C1")))).isNull();                       // no login
        assertThat(AiSavedQuestionService.owner(session(Map.of("appClientId", "C1", "clientId", "C1", "username", "ann", "role", "Admin", "tempAccessId", 1L)))).isNull();
        assertThat(AiSavedQuestionService.owner(session(Map.of("appClientId", "C1", "clientId", "C1", "username", "ann", "role", "Admin", "ntagCredId", 1L)))).isNull();
        Owner o = AiSavedQuestionService.owner(session(Map.of("appClientId", "C1", "clientId", "C1", "username", "ann", "role", "Admin")));
        assertThat(o).isEqualTo(new Owner("C1", "ann"));
        // a staff login whose AI Assistant box is unticked
        assertThat(AiSavedQuestionService.owner(session(Map.of("appClientId", "C1", "clientId", "C1", "username", "ann", "role", "Admin",
                "privileges", "{\"more.aiassistant\":false}")))).isNull();
    }

    @Test
    @DisplayName("API: refused without access before anything is read; the body cannot choose another login")
    void controller() {
        AiSavedQuestionService svc = mock(AiSavedQuestionService.class);
        AiSavedQuestionController c = new AiSavedQuestionController(svc);
        MockHttpServletRequest out = new MockHttpServletRequest();
        assertThat(c.list(out).getStatusCode().value()).isEqualTo(403);
        assertThat(c.save(new java.util.HashMap<>(Map.of("question", "x")), out).getStatusCode().value()).isEqualTo(403);
        assertThat(c.update(1L, new java.util.HashMap<>(Map.of("question", "x")), out).getStatusCode().value()).isEqualTo(403);
        assertThat(c.delete(1L, out).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(svc);
        MockHttpServletRequest ann = session(Map.of("appClientId", "C1", "clientId", "C1", "username", "ann", "role", "Admin"));
        when(svc.list(ANN)).thenReturn(new ArrayList<>());
        assertThat(c.list(ann).getStatusCode().value()).isEqualTo(200);
        c.save(new java.util.HashMap<>(Map.of("question", "x", "ownerKey", "bob", "appClientId", "OTHER")), ann);
        verify(svc).save(ANN, "x");
    }

    @Test
    @DisplayName("blank contributor: offered for a single income, and typed answers like “none” or “leave blank” are understood")
    void blankContributor() {
        assertThat(AiGuidedRecordService.SINGLE_CONTRIBUTOR_CHOICES).containsExactly("Anonymous", "Loose Offering", AiGuidedRecordService.NO_CONTRIBUTOR);
        for (String s : List.of("none", "None", "blank", "leave blank", "Leave it blank", "leave the contributor blank", "no contributor", "No-Contributor", "nobody", "no one", "skip", "N/A", "keep it blank"))
            assertThat(AiGuidedRecordService.BLANK_CONTRIBUTOR.matcher(s).matches()).as(s).isTrue();
        for (String s : List.of("Nona Blank", "John None", "Anonymous", "Mark Lee", "blank family", ""))
            assertThat(AiGuidedRecordService.BLANK_CONTRIBUTOR.matcher(s).matches()).as(s).isFalse();
        AiGuidedRecordService.Draft d = new AiGuidedRecordService.Draft();
        d.memberId = 5L; d.guestName = "x";
        AiGuidedRecordService.setNoContributor(d);
        assertThat(d.noContributor).isTrue();
        assertThat(d.memberId).isNull();
        assertThat(d.guestName).isNull();
        assertThat(d.contributorLabel).isEqualTo("No contributor");
    }

    @Test
    @DisplayName("chat panel: Save and Saved buttons, buttons under the message box outside full screen, a retrieved question is not sent")
    void chatPanel() throws Exception {
        String js = Files.readString(Paths.get("src/main/resources/static/ai-chat.js"));
        assertThat(js).contains("id=\"gaSavedBtn\"").contains("id=\"gaSaveBtn\"").contains("<div class=\"ga-actions\">")
                .contains("'html:not(.ga-full) .ga-panel:not(.ga-page) .ga-composer{flex-direction:column;align-items:stretch;}'")
                .contains("/api/ai-search/saved-questions");
        int use = js.indexOf("if (act === 'use') {");
        String useBlock = js.substring(use, js.indexOf("} else if (act === 'edit')", use));
        assertThat(useBlock).contains("el.gaInput.value = q.question").doesNotContain("send(").doesNotContain("submit(").doesNotContain("api.ask");
    }

    @Test
    @DisplayName("event page: optional Volunteers tab that reuses the Volunteers screen; the form's save is the ordinary one")
    void eventVolunteersTab() throws Exception {
        String page = Files.readString(Paths.get("src/main/resources/static/event.html"));
        assertThat(page).contains("id=\"evVolTab\"").contains("id=\"evVolFrame\"").contains("id=\"saveVolBtn\"")
                .contains("window.CGP_eventSavedAt = Date.now();")
                .contains(".action-bar button[hidden], .action-bar .wiz-off");
        String wiz = Files.readString(Paths.get("src/main/resources/static/event-wizard.js"));
        assertThat(wiz).contains("var VOL_STEP = 5;").contains("'/event-volunteers?eventId=' + encodeURIComponent(eid) + '&embed=1'")
                .contains("await saveEvent();").doesNotContain("fetch(").contains("Volunteers <span style=\"font-weight:400;opacity:.8;\">(optional)</span>");
        String vol = Files.readString(Paths.get("src/main/resources/static/event-volunteers.html"));
        assertThat(vol).contains("html.cgp-embed .sidebar").contains("window.self !== window.top");
    }

    @Test
    @DisplayName("migration: one new table, nothing that changes or removes existing data")
    void migration() throws Exception {
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        int at = sql.indexOf("Genius Assistant: saved questions");
        assertThat(at).isPositive();
        int next = sql.indexOf("\n-- ──", sql.indexOf("\n-- ──", at) + 1);
        String mine = sql.substring(at, next < 0 ? sql.length() : next);
        assertThat(mine).contains("CREATE TABLE IF NOT EXISTS ai_saved_question");
        assertThat(mine.toUpperCase()).doesNotContain("DROP ").doesNotContain("DELETE ").doesNotContain("UPDATE ").doesNotContain("ALTER TABLE");
    }
}
