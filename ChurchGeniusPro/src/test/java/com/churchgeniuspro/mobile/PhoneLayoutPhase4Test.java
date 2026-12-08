package com.churchgeniuspro.mobile;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phone layout and speed, phase 4 (2026-12-07): bottom navigation that follows the
 * sidebar's own permission filtering, cards for marked tables, 44 px touch targets,
 * and response compression. These hold the wiring; the look was checked in a browser
 * at 390 px.
 */
@DisplayName("Phase 4 — phone layout and compression")
class PhoneLayoutPhase4Test {

    private static final Path STATIC = Paths.get("src/main/resources/static");

    private static String read(String name) throws Exception {
        return Files.readString(STATIC.resolve(name));
    }

    @Test
    @DisplayName("the shell loads mobile-shell.js, which makes no requests and builds its markup without innerHTML")
    void helperIsLoadedAndInert() throws Exception {
        assertThat(read("shell.js")).contains("add('/mobile-shell.js', 'mobile-shell-script')");
        String js = read("mobile-shell.js");
        assertThat(js).doesNotContain("innerHTML", "fetch(", "XMLHttpRequest", "localStorage.setItem", "document.cookie");
    }

    @Test
    @DisplayName("bottom navigation: a tab exists only when the filtered sidebar offers that page; Menu opens the existing sidebar")
    void bottomNavFollowsTheSidebar() throws Exception {
        String js = read("mobile-shell.js");
        // Every destination except Home is gated on the sidebar; nothing is decided from the role here.
        assertThat(js).contains("t.always || sidebarOffers(t.href)");
        assertThat(js).contains("href: '/home',       always: true");
        for (String href : new String[]{"/viewfamily", "/income", "/events"}) {
            assertThat(js).contains("href: '" + href + "' }");
            assertThat(read("shell.js")).as("the sidebar still has %s", href).contains("href: '" + href + "'");
        }
        // Hidden by the same inline styles shell.js / session.js use for permissions.
        assertThat(js).contains("b.style.display === 'none'", "item.style.display === 'none'", ".nav-item:not(#favNavItem)");
        assertThat(js).contains("window.toggleSidebar()");
        // Staff shell only: never the member portal.
        assertThat(js).contains("role === 'Member'");
        // The sidebar's own structure is not touched by this phase.
        assertThat(js).doesNotContain("CGP_MENU", "ROLE_SECTIONS");
    }

    @Test
    @DisplayName("the bar is phone-only and sits in its own row, so it never covers page content")
    void bottomNavStyles() throws Exception {
        String css = read("mobile.css");
        assertThat(css).contains(".cgp-bnav-bar { display: none; }");
        String phone = css.substring(css.indexOf("/* ── 1. Bottom navigation"));
        assertThat(phone).contains("@media (max-width: 768px)", "min-height: 56px", "env(safe-area-inset-bottom");
        assertThat(phone).doesNotContain("position: fixed");
        assertThat(read("mobile-shell.js")).contains("main.appendChild(bar)");
        assertThat(css).contains("@media print { .cgp-bnav-bar { display: none !important; } }");
    }

    @Test
    @DisplayName("cards: only marked tables, labelled from their own headings; message rows are left alone; any table can opt out")
    void tableCards() throws Exception {
        String css = read("mobile.css");
        assertThat(css).contains("@media (max-width: 600px)", "content: attr(data-label)",
                "table[data-cgp-cards]:not([data-cgp-cards=\"off\"]) tr");
        String js = read("mobile-shell.js");
        assertThat(js).contains("table[data-cgp-cards]", "getAttribute('data-cgp-cards') === 'off'", "cgp-card-full");

        assertThat(read("viewUsers.html")).contains("<table class=\"users-table\" data-cgp-cards>");
        assertThat(read("meeting.html")).contains("id=\"meetingsTable\" data-cgp-cards>");
        assertThat(read("income.html")).contains("<table class=\"txn-table\" data-cgp-cards>");
        assertThat(read("expense.html")).contains("<table class=\"expense-table\" data-cgp-cards>");
        assertThat(read("viewFamily.html")).contains("<table class=\"member-results-table\" data-cgp-cards>");
        assertThat(read("event.html")).contains("<table class=\"reg-table\" data-cgp-cards>");
        for (String page : new String[]{"viewUsers.html", "meeting.html", "income.html", "expense.html", "viewFamily.html", "event.html"}) {
            assertThat(read(page)).as(page).contains("/mobile.css");
        }
        // Tables that were not chosen keep scrolling sideways, as before.
        assertThat(read("viewFamily.html")).contains("<table class=\"sub-row-table\">");
    }

    @Test
    @DisplayName("touch targets: 44 px on touch screens at phone width only")
    void touchTargets() throws Exception {
        String css = read("mobile.css");
        String block = css.substring(css.indexOf("/* ── 3. Touch targets"));
        assertThat(block).contains("@media (max-width: 768px) and (pointer: coarse)", "min-height: 44px");
    }

    @Test
    @DisplayName("text responses are compressed; images and streams are not in the list")
    void compression() throws Exception {
        Properties p = new Properties();
        try (var in = Files.newInputStream(Paths.get("src/main/resources/application.properties"))) { p.load(in); }
        assertThat(p.getProperty("server.compression.enabled")).isEqualTo("true");
        String types = p.getProperty("server.compression.mime-types");
        assertThat(types).contains("text/html", "application/javascript", "text/css", "application/json");
        assertThat(types).doesNotContain("image/png", "image/jpeg", "event-stream", "application/pdf", "octet-stream");
        assertThat(read("sw.js")).containsPattern("const CACHE_VERSION = 'cgp-v\\d+';");
    }
}
