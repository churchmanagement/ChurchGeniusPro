/**
 * mobile-shell.js — phone layout helpers for the staff shell (2026-12-07).
 *
 *  1. Bottom navigation (≤ 768 px): Home, People, Giving, Events, Menu.
 *     It adds no navigation of its own: a tab is shown only when the sidebar
 *     currently offers the same destination, so the role and permission rules
 *     that shell.js / session.js apply to the sidebar decide it. "Menu" opens the
 *     existing sidebar, whose sections and sub-sections are unchanged.
 *     Not shown on the member portal, on pages without the shell, or on desktop.
 *
 *  2. Cards for wide tables (≤ 600 px): a table marked data-cgp-cards has each
 *     cell labelled with its column heading (data-label), and mobile.css lays
 *     each row out as a card. Rows that are a single spanning cell (empty,
 *     loading, detail rows) are left alone. Remove the attribute, or add
 *     data-cgp-cards="off", to opt a table out.
 *
 * Loaded by shell.js on every page that has the shell. Pure presentation: no
 * requests, no storage, no data.
 */
(function () {
  'use strict';
  if (window.CGP_MOBILE_SHELL) return;
  window.CGP_MOBILE_SHELL = true;

  /* ── 1. Bottom navigation ─────────────────────────────────────────────── */

  var TABS = [
    { key: 'home',   label: 'Home',   icon: '🏠', href: '/home',       always: true },
    { key: 'people', label: 'People', icon: '👪', href: '/viewfamily' },
    { key: 'giving', label: 'Giving', icon: '💵', href: '/income' },
    { key: 'events', label: 'Events', icon: '📅', href: '/events' }
  ];

  function isStaffShell() {
    if (!document.getElementById('sidebarNav')) return false;
    if (!document.querySelector('.main-area')) return false;
    var role = (localStorage.getItem('role') || '').trim();
    if (!role || role === 'Member') return false;            // member portal keeps its own layout
    return true;
  }

  /** True when the sidebar, as filtered for this user, offers this destination. */
  function sidebarOffers(href) {
    var nav = document.getElementById('sidebarNav');
    if (!nav) return false;
    var btns = nav.querySelectorAll('.nav-item:not(#favNavItem) .nav-sub-btn[data-fav-href]');
    for (var i = 0; i < btns.length; i++) {
      var b = btns[i];
      if (b.getAttribute('data-fav-href') !== href) continue;
      if (b.style.display === 'none') continue;
      var item = b.closest('.nav-item');
      if (item && item.style.display === 'none') continue;
      return true;
    }
    return false;
  }

  function currentPath() {
    return (window.location.pathname || '/').replace(/\/+$/, '') || '/';
  }

  function renderBottomNav() {
    var main = document.querySelector('.main-area');
    if (!main) return;
    var bar = document.getElementById('cgpBottomNav');
    if (!isStaffShell()) {
      if (bar) bar.remove();
      document.body.classList.remove('cgp-bnav');
      return;
    }
    if (!bar) {
      bar = document.createElement('nav');
      bar.id = 'cgpBottomNav';
      bar.className = 'cgp-bnav-bar';
      bar.setAttribute('aria-label', 'Quick navigation');
      main.appendChild(bar);
    }
    var here = currentPath();
    var wanted = TABS.filter(function (t) { return t.always || sidebarOffers(t.href); });
    var sig = wanted.map(function (t) { return t.key; }).join(',') + '|' + here;
    if (bar.getAttribute('data-sig') === sig) return;          // nothing changed
    bar.setAttribute('data-sig', sig);
    bar.textContent = '';
    wanted.forEach(function (t) {
      var a = document.createElement('a');
      a.className = 'cgp-bnav-tab' + (here === t.href ? ' active' : '');
      a.href = t.href;
      if (here === t.href) a.setAttribute('aria-current', 'page');
      var i = document.createElement('span'); i.className = 'cgp-bnav-icon'; i.setAttribute('aria-hidden', 'true'); i.textContent = t.icon;
      var l = document.createElement('span'); l.className = 'cgp-bnav-label'; l.textContent = t.label;
      a.appendChild(i); a.appendChild(l);
      bar.appendChild(a);
    });
    var menu = document.createElement('button');
    menu.type = 'button';
    menu.className = 'cgp-bnav-tab';
    menu.setAttribute('aria-label', 'Open the menu');
    var mi = document.createElement('span'); mi.className = 'cgp-bnav-icon'; mi.setAttribute('aria-hidden', 'true'); mi.textContent = '☰';
    var ml = document.createElement('span'); ml.className = 'cgp-bnav-label'; ml.textContent = 'Menu';
    menu.appendChild(mi); menu.appendChild(ml);
    menu.addEventListener('click', function () { if (typeof window.toggleSidebar === 'function') window.toggleSidebar(); });
    bar.appendChild(menu);
    document.body.classList.add('cgp-bnav');
  }

  /* ── 2. Cards for wide tables ─────────────────────────────────────────── */

  function headings(table) {
    var row = table.tHead && table.tHead.rows.length ? table.tHead.rows[table.tHead.rows.length - 1] : null;
    if (!row) return null;
    var out = [];
    for (var i = 0; i < row.cells.length; i++) {
      var c = row.cells[i];
      var span = c.colSpan || 1;
      var text = (c.textContent || '').replace(/\s+/g, ' ').trim();
      for (var s = 0; s < span; s++) out.push(text);
    }
    return out;
  }

  function labelTable(table) {
    if (table.getAttribute('data-cgp-cards') === 'off') return;
    var heads = headings(table);
    if (!heads) return;
    for (var b = 0; b < table.tBodies.length; b++) {
      var rows = table.tBodies[b].rows;
      for (var r = 0; r < rows.length; r++) {
        var cells = rows[r].cells;
        // A lone spanning cell is a message or a detail panel, not a record.
        if (cells.length === 1 && (cells[0].colSpan || 1) > 1) {
          if (!rows[r].classList.contains('cgp-card-full')) rows[r].classList.add('cgp-card-full');
          continue;
        }
        var col = 0;
        for (var c = 0; c < cells.length; c++) {
          var label = heads[col] || '';
          if (cells[c].getAttribute('data-label') !== label) cells[c].setAttribute('data-label', label);
          col += cells[c].colSpan || 1;
        }
      }
    }
  }

  function labelAll() {
    var tables = document.querySelectorAll('table[data-cgp-cards]');
    for (var i = 0; i < tables.length; i++) labelTable(tables[i]);
  }

  /* ── Wiring ───────────────────────────────────────────────────────────── */

  var timer = null;
  function refresh() {
    timer = null;
    try { renderBottomNav(); } catch (e) { /* presentation only */ }
    try { labelAll(); } catch (e) { /* presentation only */ }
  }
  function schedule() {
    if (timer) return;
    timer = setTimeout(refresh, 60);
  }

  function start() {
    refresh();
    // Rows arrive after page load, and session.js filters the sidebar once the
    // permissions are known: follow both. Our own writes are no-ops when nothing
    // changed, so this cannot loop.
    if (window.MutationObserver) {
      new MutationObserver(schedule).observe(document.body, {
        childList: true, subtree: true, attributes: true, attributeFilter: ['style']
      });
    }
    window.addEventListener('storage', schedule);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();

  // For tests and for pages that re-render a table and want it labelled at once.
  window.CGP_labelCardTables = labelAll;
})();
