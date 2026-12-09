package com.churchgeniuspro.enhancements;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2026-12-08: on Account &amp; Privacy the text size could be raised but never set back to Standard.
 * The page read the current size once, before shell.js (which owns it) had loaded, so it always
 * believed the size was Standard: that button looked selected and clicking it did nothing.
 */
@DisplayName("Text size — Standard can be chosen again")
class TextSizeBackToStandardTest {

    @Test
    @DisplayName("the page reads the current size when it is needed, with the stored value as a fallback")
    void readsSizeLate() throws Exception {
        String page = Files.readString(Paths.get("src/main/resources/static/accountPrivacy.html"));
        int at = page.indexOf("// Phase 11: text size.");
        String block = page.substring(at, page.indexOf("function renderRequest(r)", at));
        assertThat(block).contains("function current()").contains("localStorage.getItem('cgpTextSize')")
                .contains("if (next === current()) return;")
                .contains("window.addEventListener('load', mark);")
                .doesNotContain("var now = (window.CGP_textSize && window.CGP_textSize()) || 'standard';\n      document");
        // shell.js still loads after the page's own script — the reason the size must be read late
        assertThat(page.indexOf("<script src=\"/shell.js\"")).isGreaterThan(at);
        assertThat(page).contains("body { margin:0;");
    }

    @Test
    @DisplayName("the vh / vw correction runs only in browsers where zoom enlarges those units")
    void vhCorrectionIsMeasured() throws Exception {
        String shell = Files.readString(Paths.get("src/main/resources/static/shell.js"));
        int probe = shell.indexOf("function vhGrowsWithZoom()"), rewrite = shell.indexOf("var UNIT = /");
        assertThat(probe).isPositive();
        assertThat(shell.indexOf("if (!vhGrowsWithZoom()) return;")).isBetween(probe, rewrite);
        assertThat(shell.indexOf("document.documentElement.style.zoom = String(z);")).isLessThan(probe);   // the size itself is always applied
    }
}
