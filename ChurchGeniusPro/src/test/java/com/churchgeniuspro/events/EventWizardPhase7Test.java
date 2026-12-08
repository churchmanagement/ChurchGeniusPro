package com.churchgeniuspro.events;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step-by-step event creation and duplicate-an-event, phase 7 (2026-12-07).
 * The form's fields and its save path are unchanged; these hold the wiring. The
 * behaviour (steps, per-step checks, the copy's contents) was run in a headless
 * browser at 1100 px and 390 px.
 */
@DisplayName("Phase 7 — event steps and duplicate")
class EventWizardPhase7Test {

    private static final Path STATIC = Paths.get("src/main/resources/static");

    private static String read(String name) throws Exception {
        return Files.readString(STATIC.resolve(name));
    }

    @Test
    @DisplayName("every form section belongs to one of the four steps, so no field can be hidden on every step")
    void everySectionHasAStep() throws Exception {
        String html = read("event.html");
        String form = html.substring(html.indexOf("<div class=\"form-card-body\">"), html.indexOf("<!-- /.form-card-body -->"));
        Matcher m = Pattern.compile("<div class=\"sub-section\"[^>]*>").matcher(form);
        int sections = 0;
        while (m.find()) {
            sections++;
            assertThat(m.group()).as("section tag").containsPattern("data-wiz-step=\"[1-4]\"");
        }
        assertThat(sections).isEqualTo(8);
        for (int step = 1; step <= 4; step++) {
            assertThat(form).contains("data-wiz-step=\"" + step + "\"");
        }
    }

    @Test
    @DisplayName("the page loads the wizard after its own script and tells it when the form switches between new and edit")
    void pageWiring() throws Exception {
        String html = read("event.html");
        assertThat(html).contains("<script src=\"/event-wizard.js\"></script>");
        assertThat(html).contains("wizSync({ reset: true });");
        assertThat(html).contains("id=\"wizBack\"", "id=\"wizNext\"", "id=\"wizToggle\"", "id=\"wizBar\"", "id=\"wizReview\"");
        // Save still goes through the page's own saveEvent(); the wizard adds no save path.
        assertThat(html).contains("id=\"saveBtn\" type=\"button\" onclick=\"saveEvent()\"");
    }

    @Test
    @DisplayName("the wizard makes one read request and never writes: a copy is saved by the ordinary Save")
    void wizardNeverWrites() throws Exception {
        String js = read("event-wizard.js");
        assertThat(js).contains("CGP_api('/api/events/' + encodeURIComponent(id))");
        assertThat(js).doesNotContain("method:", "'POST'", "'PUT'", "'DELETE'", "fetch(", "XMLHttpRequest", "document.cookie");
        // Steps apply to new events only.
        assertThat(js).contains("function active() { return !isEditing() && !prefOff(); }");
    }

    @Test
    @DisplayName("a copy starts as a new event with no code, dates or public link carried over")
    void copyDropsIdentityAndDates() throws Exception {
        String js = read("event-wizard.js");
        assertThat(js).contains("resetForm();");
        assertThat(js).contains("copy.eventCode = '';", "copy.eventDate = '';", "copy.registrationEndDate = '';",
                "copy.encryptedId = null;", "copy.id = null;");
        assertThat(js).contains("generateCode();");
        assertThat(js).contains("pendingImageData = src.imageData || null;");
    }

    @Test
    @DisplayName("Duplicate on the Events page is offered only with the edit permission, on cards and past rows")
    void duplicateButtonsAreGated() throws Exception {
        String html = read("events.html");
        Matcher m = Pattern.compile("[^\\n]*copyFrom=[^\\n]*").matcher(html);
        int found = 0;
        while (m.find()) {
            found++;
            int lineStart = m.start();
            String context = html.substring(Math.max(0, lineStart - 120), m.end());
            assertThat(context).contains("canDoEventAction('general.events.edit')");
        }
        assertThat(found).isEqualTo(2);
    }
}
