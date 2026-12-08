package com.churchgeniuspro.accessibility;

import com.churchgeniuspro.pastor.service.SermonAiService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 11 (2026-12-07): "Larger text", the accessibility pass, and the two
 * sermon-to-content actions. The colour and label work was measured with an
 * automated WCAG 2.1 A/AA check (axe-core) over all 145 pages as they load; these
 * tests keep the parts of it that plain text can hold, so a later edit cannot
 * quietly bring back a light grey that was removed.
 */
@DisplayName("Phase 11 — larger text, accessibility, sermon content")
class AccessibilityPhase11Test {

    private static final Path STATIC = Paths.get("src/main/resources/static");

    private static String read(String name) throws Exception {
        return Files.readString(STATIC.resolve(name));
    }

    /** Relative luminance contrast of two #rrggbb colours (WCAG 2.1). */
    private static double contrast(String a, String b) {
        double la = lum(a), lb = lum(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static double lum(String hex) {
        double[] c = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = Integer.parseInt(hex.substring(1 + i * 2, 3 + i * 2), 16) / 255.0;
            c[i] = v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    @Test
    @DisplayName("the greys that replaced the light ones pass 4.5 to 1 on white and on the app's page background")
    void replacementGreysPass() {
        for (String grey : List.of("#6b6b6b", "#696f81", "#756c7c", "#5f6787")) {
            assertThat(contrast(grey, "#ffffff")).as(grey + " on white").isGreaterThanOrEqualTo(4.5);
            assertThat(contrast(grey, "#f5f6fa")).as(grey + " on the page background").isGreaterThanOrEqualTo(4.5);
        }
        // The ones they replaced did not.
        for (String old : List.of("#888888", "#aaaaaa", "#9fa8c4", "#999999")) {
            assertThat(contrast(old, "#ffffff")).as(old).isLessThan(4.5);
        }
    }

    @Test
    @DisplayName("page subtitles, the most common failing text, no longer use a light grey on any page")
    void subtitlesAreReadable() throws Exception {
        Pattern rule = Pattern.compile("\\.page-subtitle\\s*\\{[^}]*?(?<![-\\w])color\\s*:\\s*(#[0-9a-fA-F]{3,6})");
        List<String> failing = new ArrayList<>();
        try (Stream<Path> files = Files.list(STATIC)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".html"))::iterator) {
                Matcher m = rule.matcher(Files.readString(f));
                while (m.find()) {
                    String c = m.group(1).toLowerCase();
                    if (c.length() == 4) c = "#" + c.charAt(1) + c.charAt(1) + c.charAt(2) + c.charAt(2) + c.charAt(3) + c.charAt(3);
                    if (contrast(c, "#f5f6fa") < 4.5) failing.add(f.getFileName() + " " + c);
                }
            }
        }
        assertThat(failing).isEmpty();
    }

    @Test
    @DisplayName("fields the check found without a name now have one")
    void fieldsHaveNames() throws Exception {
        assertThat(read("connect.html")).contains("<input id=\"firstName\" aria-label=\"First Name\"",
                "<select id=\"gender\" aria-label=\"Gender\"");
        assertThat(read("donationReview.html")).contains("id=\"stIncomeFund\" aria-label=\"Income fund\"");
        assertThat(read("events.html")).contains("id=\"typeFilter\" aria-label=\"Event type\"");
        assertThat(read("expense.html")).contains("id=\"fMethod\" aria-label=\"Payment method\"");
        assertThat(read("filesUpload.html")).contains("id=\"fileInput\" aria-label=\"Choose a file to upload\"");
    }

    @Test
    @DisplayName("Larger text: three sizes, kept per browser, applied by shell.js on every signed-in page")
    void largerText() throws Exception {
        String shell = read("shell.js");
        assertThat(shell).contains("var SIZES = { standard: 1, large: 1.15, larger: 1.3 };",
                "localStorage.getItem('cgpTextSize')", "document.documentElement.style.zoom = String(z);",
                "window.CGP_setTextSize = function (next)");
        // Nothing is rewritten at the Standard size.
        assertThat(shell.indexOf("if (z === 1) return;")).isLessThan(shell.indexOf("document.documentElement.style.zoom = String(z);"));
        String page = read("accountPrivacy.html");
        assertThat(page).contains("id=\"apDisplayCard\"", "data-size=\"standard\"", "data-size=\"large\"", "data-size=\"larger\"",
                "role=\"radiogroup\"");
        // Signing out keeps the device's text size.
        String session = read("session.js");
        int clear = session.indexOf("localStorage.clear();");
        assertThat(session.substring(clear - 200, clear + 160)).contains("getItem('cgpTextSize')", "setItem('cgpTextSize', textSize)");
    }

    @Test
    @DisplayName("keyboard: a skip link on every signed-in page and one visible focus ring")
    void keyboard() throws Exception {
        assertThat(read("shell.js")).contains("a.className = 'cgp-skip';", "a.textContent = 'Skip to main content';");
        String css = read("shell.css");
        assertThat(css).contains(".cgp-skip:focus { top: 8px; }", "html a:focus-visible, html button:focus-visible");
        // The style sheet used to end inside an unclosed rule, which swallowed anything added after it.
        long open = css.chars().filter(ch -> ch == '{').count(), close = css.chars().filter(ch -> ch == '}').count();
        assertThat(open).isEqualTo(close);
    }

    @Test
    @DisplayName("sermon-to-content: social posts and a newsletter recap are sermon actions, with the no-invention rules")
    void sermonContent() {
        assertThat(SermonAiService.ACTIONS).containsKeys("social", "newsletter");
        assertThat(SermonAiService.ACTIONS.get("social")[0]).isEqualTo("Social posts");
        assertThat(SermonAiService.ACTIONS.get("social")[1]).contains("three short social media posts", "No invented quotes", "reference only");
        assertThat(SermonAiService.ACTIONS.get("newsletter")[0]).isEqualTo("Newsletter recap");
        assertThat(SermonAiService.ACTIONS.get("newsletter")[1]).contains("150–200 word", "no verse text");
        // They are sermon actions, not "resources".
        assertThat(SermonAiService.actionList()).filteredOn(a -> List.of("social", "newsletter").contains(a.get("key")))
                .hasSize(2).allSatisfy(a -> assertThat(a.get("resource")).isEqualTo(false));
    }
}
