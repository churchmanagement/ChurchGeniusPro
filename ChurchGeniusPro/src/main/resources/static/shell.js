/**
 * shell.js — Shared sidebar / topbar / footer shell for all authenticated pages.
 *
 * Reads window.CGP_PAGE = { activePage, pageTitle, openSection, customTopbar }
 * before doing anything. Must be included BEFORE session.js.
 *
 * Exposes globals:
 *   window.toggleSidebar   — toggled by session.js (mobile-aware override)
 *   window.onNavClick      — used by rendered nav buttons
 *   window.CGP_renderNav   — render / re-render the sidebar nav
 *   window.renderNav       — alias for CGP_renderNav (backward compat)
 *   window.CGP_MENU        — canonical menu definition
 *   window.CGP_ROLE_SECTIONS — role → allowed section IDs
 *   window.postNavigate    — POST-based page navigation (keeps IDs out of URL)
 */

/* ── Phase 11 (2026-12-07): "Larger text" ─────────────────────────────────────
 * Every size in the app is in px, so text cannot be enlarged on its own. The
 * setting scales the whole page instead (CSS zoom on <html>): Standard, Large
 * (115%) or Larger (130%). It is remembered per browser (localStorage key
 * cgpTextSize) because the right size depends on the screen, not the account.
 * Set on Account & Privacy; applied here because shell.js is on every signed-in
 * page, the member portal included.
 *
 * CSS zoom also enlarges vh / vw lengths (a 90vh pop-up would become taller than
 * the screen), so when a size is on, every vh / vw value in the page's style
 * rules is divided by the same factor. Nothing here runs at the Standard size.
 */
(function () {
  var SIZES = { standard: 1, large: 1.15, larger: 1.3 };
  var size = 'standard';
  try { size = localStorage.getItem('cgpTextSize') || 'standard'; } catch (e) { /* private mode */ }
  if (!SIZES[size]) size = 'standard';
  var z = SIZES[size];

  window.CGP_textSize = function () { return size; };
  window.CGP_setTextSize = function (next) {
    if (!SIZES[next]) return;
    try {
      if (next === 'standard') localStorage.removeItem('cgpTextSize'); else localStorage.setItem('cgpTextSize', next);
    } catch (e) { /* private mode: applies to nothing, so say nothing */ }
    window.location.reload();
  };

  document.documentElement.setAttribute('data-text-size', size);
  if (z === 1) return;
  document.documentElement.style.zoom = String(z);

  // 2026-12-08 fix: not every browser enlarges vh / vw under CSS zoom. Where it does not, dividing
  // them made every full-height page stop at about three-quarters of the window. So measure first:
  // a 100vh box against a box pinned to the top and bottom of the window. Only when the 100vh box
  // comes out taller is the correction below needed.
  function vhGrowsWithZoom() {
    try {
      var host = document.body || document.documentElement;
      var pinned = document.createElement('div'), tall = document.createElement('div');
      pinned.style.cssText = 'position:fixed;top:0;bottom:0;left:0;width:1px;visibility:hidden;pointer-events:none;';
      tall.style.cssText = 'position:fixed;top:0;left:0;width:1px;visibility:hidden;pointer-events:none;';
      tall.style.height = '100vh';
      host.appendChild(pinned); host.appendChild(tall);
      var a = pinned.getBoundingClientRect().height, b = tall.getBoundingClientRect().height;
      host.removeChild(pinned); host.removeChild(tall);
      if (!(a > 0) || !(b > 0)) return true;          // cannot tell: keep the behaviour this shipped with
      return b > a * 1.05;
    } catch (e) { return true; }
  }
  window.CGP_vhGrowsWithZoom = vhGrowsWithZoom;
  if (!vhGrowsWithZoom()) return;

  var UNIT = /(\d*\.?\d+)(dvh|svh|lvh|vh|vw)\b/g;
  // Each rule is rewritten once: the browser simplifies calc(90vh / 1.3) to a plain
  // vh number, so a second pass could not tell it had already been divided.
  var done = new WeakSet();
  function fixStyle(style) {
    if (done.has(style)) return;
    done.add(style);
    for (var i = 0; i < style.length; i++) {
      var prop = style[i], val = style.getPropertyValue(prop);
      if (!val || val.indexOf('v') < 0 || !UNIT.test(val)) { UNIT.lastIndex = 0; continue; }
      UNIT.lastIndex = 0;
      style.setProperty(prop, val.replace(UNIT, 'calc($1$2 / ' + z + ')'), style.getPropertyPriority(prop));
    }
  }
  function fixRules(rules) {
    for (var i = 0; i < rules.length; i++) {
      var r = rules[i];
      if (r.style) fixStyle(r.style);
      if (r.cssRules) fixRules(r.cssRules);
    }
  }
  function fixAll() {
    for (var i = 0; i < document.styleSheets.length; i++) {
      var rules;
      try { rules = document.styleSheets[i].cssRules; } catch (e) { continue; }   // another site's style sheet
      if (rules) fixRules(rules);
    }
    var inline = document.querySelectorAll('[style*="vh"], [style*="vw"]');
    for (var j = 0; j < inline.length; j++) fixStyle(inline[j].style);
  }
  fixAll();
  document.addEventListener('DOMContentLoaded', fixAll);
  window.addEventListener('load', function () { fixAll(); setTimeout(fixAll, 1500); });
})();

/* ── Phase 11: "Skip to main content" for keyboard and screen-reader users ──── */
document.addEventListener('DOMContentLoaded', function () {
  var main = document.querySelector('main.page-content, .page-content, main');
  if (!main || document.querySelector('.cgp-skip')) return;
  if (!main.id) main.id = 'pageContent';
  if (!main.hasAttribute('tabindex')) main.setAttribute('tabindex', '-1');
  var a = document.createElement('a');
  a.className = 'cgp-skip';
  a.href = '#' + main.id;
  a.textContent = 'Skip to main content';
  a.addEventListener('click', function (e) { e.preventDefault(); main.focus(); main.scrollIntoView(); });
  document.body.insertBefore(a, document.body.firstChild);
});

/**
 * Navigates to `path` via a POST form submission so that record IDs are sent
 * in the request body rather than exposed in the browser URL / history.
 *
 * @param {string} path   - destination URL (e.g. '/family')
 * @param {Object} params - key/value pairs to send as hidden form fields
 * @param {string} [target='_self'] - optional link target ('_blank' etc.)
 */
window.postNavigate = function (path, params, target) {
  var form = document.createElement('form');
  form.method = 'POST';
  form.action = path;
  form.target = target || '_self';
  Object.keys(params).forEach(function (key) {
    var inp = document.createElement('input');
    inp.type  = 'hidden';
    inp.name  = key;
    inp.value = params[key];
    form.appendChild(inp);
  });
  document.body.appendChild(form);
  form.submit();
};
/* ── Member name formatting (nickname-aware) ─────────────────────────────
 * When a member has a nickname, names display as "First Last (Nickname)"
 * everywhere — EXCEPT legal documents (tax reports, certificates).
 *   CGP_memberName(first, last, nick)      → plain text  "John Smith (Johnny)"
 *   CGP_memberNameHtml(first, last, nick)  → HTML with the nickname in a
 *                                            smaller, lighter font.
 * Both accept a single member-object argument too:
 *   CGP_memberName(m)  where m has {firstName,lastName,nickname} (or displayName).
 */
window.CGP_memberName = function (first, last, nick) {
  if (first && typeof first === 'object') {
    var m = first;
    if (m.displayName) return String(m.displayName);
    nick = m.nickname; last = m.lastName; first = m.firstName;
  }
  var base = [first, last].filter(function (s) { return s && String(s).trim(); })
                          .map(function (s) { return String(s).trim(); }).join(' ');
  var n = (nick == null) ? '' : String(nick).trim();
  return n ? (base ? base + ' (' + n + ')' : '(' + n + ')') : base;
};
window.CGP_memberNameHtml = function (first, last, nick) {
  var fO = first, lO = last, nO = nick;
  if (first && typeof first === 'object') {
    fO = first.firstName; lO = first.lastName; nO = first.nickname;
  }
  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }
  var base = [fO, lO].filter(function (s) { return s && String(s).trim(); })
                     .map(function (s) { return String(s).trim(); }).join(' ');
  var n = (nO == null) ? '' : String(nO).trim();
  if (!n) return esc(base);
  return esc(base) + ' <span class="cgp-nickname">(' + esc(n) + ')</span>';
};

(function () {
  'use strict';

  // Load the unified button design system on every app-shell page (one place,
  // no per-page edits). Injected immediately so it applies before paint.
  (function injectButtonsCss() {
    if (document.getElementById('cgp-buttons-css')) return;
    var l = document.createElement('link');
    l.rel = 'stylesheet';
    l.href = '/buttons.css';
    l.id = 'cgp-buttons-css';
    (document.head || document.documentElement).appendChild(l);
  })();

  // Styling for the nickname suffix produced by CGP_memberNameHtml.
  (function injectNicknameCss() {
    if (document.getElementById('cgp-nickname-css')) return;
    var s = document.createElement('style');
    s.id = 'cgp-nickname-css';
    s.textContent = '.cgp-nickname{font-size:.85em;color:#6b7280;font-weight:400;}'
      // Favorites permission OFF → hide every add/remove-favorite star anywhere.
      + '.cgp-fav-off .fav-star{display:none !important;}'
      // Inline favorite star for in-page subsections / cards / tabs.
      + '.cgp-fav-able{position:relative;}'
      + '.cgp-inline-fav{position:absolute;top:10px;right:12px;margin:0;flex:none;'
      + 'opacity:.45;color:#b0a3ab;font-size:18px;line-height:1;cursor:pointer;z-index:3;}'
      + '.cgp-inline-fav:hover{opacity:1;color:#f5b301;}'
      + '.cgp-inline-fav.on{opacity:1;color:#f5b301;}';
    (document.head || document.documentElement).appendChild(s);
  })();

  // Per-account sidebar favorites (loaded from /api/favorites after bootstrap).
  window.CGP_FAVORITES = window.CGP_FAVORITES || [];

  /* ── Canonical menu ──────────────────────────────────────────────── */
  // Order: MY PROFILE → ADMIN → ACCOUNTING → GENERAL → ACTIVITY CORNER → MORE
  // The top-level REMINDERS section is kept for active-page detection but is
  // no longer rendered in the sidebar — Reminders are now a sub-item of GENERAL.
  /** True inside the iOS / Android app (user-agent marker or the native bridge). */
  function isAppShellUA() {
    try {
      return /ChurchGeniusProApp\//.test(navigator.userAgent || '') || !!(window.CGP_NATIVE && window.CGP_NATIVE.isNative)
          || !!(window.Capacitor && window.Capacitor.isNativePlatform && window.Capacitor.isNativePlatform());
    } catch (e) { return false; }
  }

  var MENU = [
    { id: 'members', label: 'My Profile', icon: '&#x1F465;', children: [
        { id: 'members/family',    label: 'Family',        icon: '&#x1F46A;', href: '#mbr-family'       },
        { id: 'members/give',      label: 'Contributions', icon: '&#x1F4B0;', href: '#mbr-give'         },
        { id: 'members/groups',    label: 'Groups',        icon: '&#x1F465;', href: '#mbr-groups'       },
        { id: 'members/classes',   label: 'Classes',       icon: '&#x1F4DA;', href: '#mbr-sundaySchool' },
        { id: 'members/volunteer', label: 'Volunteer',     icon: '&#x1F64B;', href: '#mbr-volunteer'    },
        { id: 'members/directory', label: 'Directory',     icon: '&#x1F4D2;', href: '#mbr-directory'    },
        { id: 'members/songbook',  label: 'Song Book',     icon: '&#x1F3B5;', href: '/songbook'         },
        // App Store readiness D6: the person's own AI data-sharing answers (shown in the app only)
        { id: 'members/ai-data-sharing', label: 'AI Data Sharing', icon: '&#x1F510;', href: '/aiDataSharing', appOnly: true }
    ]},
    { id: 'admin', label: 'Admin', icon: '&#x1F451;', children: [
        // 2026-11-16: church login only (the page and its APIs already refuse every other role). churchOnly keeps
        // it out of the menu at render time, so it never shows even on a page where the role filter has not run.
        { id: 'admin/users',               label: 'Users',               icon: '&#x1F464;', href: '/viewusers',   churchOnly: true },
        // Temporary Access is reachable from the Users page (button next to "Add User"),
        // so it is intentionally NOT a side-nav item.
        // Meetings moved to General (general/meetings) per product change.
        { id: 'admin/family',              label: 'Families',            icon: '&#x1F46A;', href: '/viewfamily'           },
        { id: 'admin/groups',              label: 'Groups',              icon: '&#x1F465;', href: '/groups'               },
        { id: 'admin/membership-requests', label: 'Membership Requests', icon: '&#x1F4E8;', href: '/membershipRequests'   },
        // Connect Submissions moved to More → Follow-Ups → "Connect With Us" tab (2026-10-01);
        // /connectAdmin now redirects there.
        { id: 'admin/unsubscribed-list',   label: 'Unsubscribed List',   icon: '&#x1F6AB;', href: '/unsubscribed-list'    },
        // { id: 'admin/files',            label: 'Files & Notes',       icon: '&#x1F4C1;', href: '/filesUpload'          }, // HIDDEN — feature temporarily disabled; do not remove
        { id: 'admin/stripe-integration',  label: 'Stripe Integration',  icon: '&#x1F4B3;', href: '/stripeIntegration'    },
        // { id: 'admin/whatsapp-integration',label: 'WhatsApp Integration',icon: '&#x1F4AC;', href: '/whatsappIntegration'  }, // HIDDEN — WhatsApp turned off for now (2026-11-06, cgp.whatsapp.enabled); do not remove
        { id: 'admin/private-access',      label: 'Private Page Access', icon: '&#x1F512;', href: '/private-access-settings' },
        { id: 'admin/ai-activity',         label: 'AI Activity',         icon: '&#x2728;',  href: '/aiActivity'              },
        // Church logins see only the Admin section, so Ticketing and the AI Assistant
        // are listed here for them (churchOnly: not rendered for any other role; staff
        // reach the same pages under More).
        { id: 'admin/ticketing',           label: 'Ticketing',           icon: '&#x1F3AB;', href: '/tickets',      churchOnly: true },
        { id: 'admin/ai-assistant',        label: 'Genius Assistant',        icon: '&#x2728;',  href: '/ai-assistant', churchOnly: true },
        // Help Center for church logins (staff reach it under More → Help Center). Opens the
        // "Account & User Management" card, which covers the Users page step by step.
        { id: 'admin/help-center',         label: 'Help Center',         icon: '&#x1F4DA;', href: '/helpCenter#account-management', churchOnly: true },
        { id: 'admin/account-privacy',     label: 'Account & Privacy',   icon: '&#x1F6E1;', href: '/accountPrivacy', churchOnly: true },   // D7
        { id: 'admin/ntag-access',         label: 'NTAG Login',          icon: '&#x1F511;', href: '/ntagAccess'          }
    ]},
    { id: 'accounting', label: 'Accounting', icon: '&#x1F4B0;', children: [
        { id: 'accounting/income',          label: 'Income',   icon: '&#x1F4B5;', href: '/income'           },
        { id: 'accounting/expense',         label: 'Expense',  icon: '&#x1F4B3;', href: '/expense'          },
        { id: 'accounting/bank-import',     label: 'Bank Import', icon: '&#x1F3E6;', href: '/bank-import'    },
        { id: 'accounting/bank-sync',       label: 'Bank Sync',   icon: '&#x1F3E6;', href: '/bankSync'         },
        { id: 'accounting/pledges',         label: 'Pledges',  icon: '&#x1F91D;', href: '/pledges'          },
        { id: 'accounting/reports',         label: 'Report',   icon: '&#x1F4CA;', href: '/accountingReports'},
        { id: 'accounting/donation-review', label: 'Donation/Give', icon: '&#x1F381;', href: '/donation-review'  },
        // Payroll is now a sub-section of Accounting; links to the Payroll landing page.
        { id: 'accounting/payroll',         label: 'Payroll',  icon: '&#x1F4B5;', href: '/payroll'          }
    ]},
    { id: 'general', label: 'General', icon: '&#x1F310;', children: [
        // Meetings moved here from Admin per product change.
        { id: 'general/meetings',     label: 'Meetings',     icon: '&#x1F4C5;', href: '/meetings'    },
        { id: 'general/attendance',   label: 'Attendance',   icon: '&#x1F4CA;', href: '/attendance'  },
        { id: 'general/events',       label: 'Events',       icon: '&#x1F389;', href: '/events'      },
        { id: 'general/kids-ministry',label: 'Ministry',     icon: '&#x26EA;',  href: '/ministry'    },
        // Outreach & Missions (2026-12-13): hidden unless the login may open it (navAccess) — on for Admin and SuperAdmin, others when ticked.
        { id: 'general/outreach',     label: 'Outreach & Missions', icon: '&#x1F91D;', href: '/outreach' },
        // { id: 'general/volunteers', label: 'Volunteers', icon: '&#x1F91D;', href: '/volunteers' }, // volunteer management is now inside each Event
        { id: 'general/notify-email', label: 'Compose Email',icon: '&#x2709;&#xFE0F;', href: '/notifyEmail' },
        // Text inbox (2026-12-08): hidden unless the church has its own texting number and the login may use it (navAccess).
        { id: 'general/text-inbox',   label: 'Text Inbox',   icon: '&#x1F4AC;', href: '/textInbox'   },
        { id: 'general/reminders',    label: 'Reminders',    icon: '&#x23F0;',  href: '/reminders'   }
    ]},
    { id: 'activity', label: 'Activity Corner', icon: '&#x1F3AE;', children: [
        { id: 'activity/guessit', label: 'Guess It', icon: '&#x1F3AF;', href: '#mbr-guessit' },
        // Public join page: anyone with the 6-character group code can play here,
        // signed in or not. Opens in a new tab so the portal session is kept.
        { id: 'activity/guessit-public', label: 'Guess It — Public Page',
          icon: '&#x1F310;', href: '/guessIt', target: '_blank' }
    ]},
    { id: 'more', label: 'More', icon: '&#x2022;&#x2022;&#x2022;', children: [
        { id: 'more/certificates',   label: 'Certificates',   icon: '&#x1F3C6;', href: '/certificates'  },
        { id: 'more/public-screens', label: 'Public Screens', icon: '&#x1F4FA;', href: '/publicScreens' },
        { id: 'more/follow-ups',     label: 'Follow-Ups',     icon: '&#x1F4CC;', href: '/followups'     },
        { id: 'more/help-center',    label: 'Help Center',    icon: '&#x1F4DA;', href: '/helpCenter'    },
        { id: 'more/ai-data-sharing', label: 'AI Data Sharing', icon: '&#x1F510;', href: '/aiDataSharing', appOnly: true },   // D6, app only
        { id: 'more/account-privacy', label: 'Account & Privacy', icon: '&#x1F6E1;', href: '/accountPrivacy' },   // D7: privacy links + delete my login
        { id: 'more/email-reports',  label: 'Email Reports',  icon: '&#x1F4E8;', href: '/emailReports'  },   // 2026-12-25: hidden by the server until reports are switched on for the church
        { id: 'more/ticketing',      label: 'Ticketing',      icon: '&#x1F3AB;', href: '/tickets'       },
        { id: 'more/ai-assistant',   label: 'Genius Assistant',   icon: '&#x2728;',  href: '/ai-assistant'  },
        { id: 'more/saved-lists',    label: 'Saved Lists',    icon: '&#x1F4CB;', href: '/savedLists'    },
        { id: 'more/ministry-report',label: 'Ministry Report',icon: '&#x1F4C8;', href: '/ministryReport'},
        { id: 'more/api-tokens',     label: 'AI Connections', icon: '&#x1F517;', href: '/apiTokens'     },
        { id: 'more/workflows',      label: 'Automations',    icon: '&#x2699;',  href: '/workflows'     },
        { id: 'more/songbook-access',label: 'Song Book Access',icon: '&#x1F3B5;', href: '/admin/songbook-access' }
    ]},
    // PASTOR'S CORNER (2026-12-02): its own main section. Shown only to logins the server allows
    // (opt-in permission 'pastor' + plan feature 'pastorsCorner') — session.js applyPastorNav and
    // the server's navAccess hide it otherwise. Never for Member / Kids Portal logins.
    { id: 'pastor', label: 'Pastor\u2019s Corner', icon: '&#x271D;', children: [
        { id: 'pastor/dashboard', label: 'Dashboard', icon: '&#x1F4D6;', href: '/pastorsCorner' },
        { id: 'pastor/new',       label: 'New Sermon', icon: '&#x2795;', href: '/pastorsCorner/sermon' },
        { id: 'pastor/library',   label: 'Sermon Library', icon: '&#x1F4DA;', href: '/pastorsCorner/library' },
        { id: 'pastor/bible',     label: 'Bible Research', icon: '&#x1F4D6;', href: '/pastorsCorner/bible' },
        { id: 'pastor/calendar',  label: 'Preaching Calendar', icon: '&#x1F4C5;', href: '/pastorsCorner/calendar' },
        { id: 'pastor/books',     label: 'Book Library', icon: '&#x1F4D7;', href: '/pastorsCorner/books' },
        { id: 'pastor/insights',  label: 'Preaching Insights', icon: '&#x1F4CA;', href: '/pastorsCorner/insights' },
        { id: 'pastor/documents', label: 'My Documents', icon: '&#x1F4C4;', href: '/pastorsCorner/documents' }
    ]},
    // REMINDERS section kept for backward-compat active-page detection only.
    // Its items now live under GENERAL → Reminders hub page (/reminders).
    { id: 'reminders', label: 'Reminders', icon: '&#x1F514;', hidden: true, children: [
        { id: 'reminders/event',   label: 'Event Reminders',    icon: '&#x1F4C5;', href: '/eventReminders' },
        { id: 'reminders/auto',    label: 'Periodic Reminders', icon: '&#x1F501;', href: '/autoReminders'  },
        { id: 'reminders/onetime', label: 'One-time Reminders', icon: '&#x23F0;',  href: '/oneReminders'   }
    ]}
  ];

  /* ── Role → allowed sections ─────────────────────────────────────── */
  // NOTE: 'members' and 'activity' are included for all staff roles so that
  // MY PROFILE and Activity Corner remain visible when the user has permission.
  // session.js's applyRoleNavFilter() further refines sub-item visibility based
  // on saved permission flags; these entries just prevent the early-render filter
  // from hiding the sections before session.js has a chance to run.
  // 'reminders' is no longer a top-level rendered section (it's now under GENERAL)
  // but is kept in the allowed list for session.js compatibility.
  var ROLE_SECTIONS = {
    'SuperAdmin': ['admin','accounting','general','more','members','activity','pastor'],
    'Church':     ['admin','pastor'],
    'Admin':      ['admin','accounting','general','more','members','activity','pastor'],
    'Accountant': ['accounting','general','more','admin','members','activity','pastor'],
    'User':       ['general','more','members','activity','pastor'],
    'Member':     ['general','members','activity','more']
  };

  /* ── Open-section state ──────────────────────────────────────────── */
  var openMenus = new Set();

  /* ── Nav click handler ───────────────────────────────────────────── */
  function onNavClick(sectionId, hasChildren) {
    if (!hasChildren) return;
    var isOpening = !openMenus.has(sectionId);

    // Accordion: close all other open sections before opening a new one
    if (isOpening) {
      openMenus.forEach(function(otherId) {
        if (otherId !== sectionId) {
          openMenus.delete(otherId);
          var otherSub   = document.getElementById('sub-'   + otherId);
          var otherArrow = document.getElementById('arrow-' + otherId);
          if (otherSub)   otherSub.classList.remove('open');
          if (otherArrow) otherArrow.classList.remove('open');
        }
      });
      openMenus.add(sectionId);
    } else {
      openMenus.delete(sectionId);
    }

    var submenu = document.getElementById('sub-' + sectionId);
    var arrow   = document.getElementById('arrow-' + sectionId);
    if (submenu) submenu.classList.toggle('open', openMenus.has(sectionId));
    if (arrow)   arrow.classList.toggle('open',   openMenus.has(sectionId));
  }

  /* ── Sidebar toggle (placeholder; session.js overrides on load) ─── */
  function toggleSidebar() {
    var sb = document.getElementById('sidebar');
    if (sb) sb.classList.toggle('collapsed');
  }

  /* ── Render nav ──────────────────────────────────────────────────── */
  function CGP_renderNav() {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl) return;

    var cfg        = window.CGP_PAGE || {};
    var activePage = cfg.activePage  || '';
    var openSec    = cfg.openSection || '';

    // Always ensure the active page's parent section is open (survives re-renders)
    if (openSec) {
      openMenus.add(openSec);
    }
    // Always open the section that contains the active page
    if (activePage) {
      var parts = activePage.split('/');
      if (parts.length > 1) {
        openMenus.add(parts[0]);
      }
    }

    var html = '';
    MENU.forEach(function (item) {
      if (item.hidden) return;   // skip sections flagged as hidden (e.g. legacy reminders)
      if (item.href) {
        // Leaf item (e.g. Help)
        var isActive = activePage === item.id ? ' active' : '';
        html += '<div class="nav-item">' +
          '<button class="nav-item-btn' + isActive + '" onclick="onNavClick(\'' + item.id + '\', false); window.location.href=\'' + item.href + '\'">' +
            '<span class="nav-icon">' + item.icon + '</span>' +
            '<span class="nav-label">' + item.label + '</span>' +
          '</button>' +
        '</div>';
        return;
      }

      var isOpen      = openMenus.has(item.id);
      var sectionActive = activePage && activePage.indexOf(item.id + '/') === 0 ? ' active' : '';

      html += '<div class="nav-item" data-nav-id="' + item.id + '">' +
        '<button class="nav-item-btn' + sectionActive + '" onclick="onNavClick(\'' + item.id + '\', true)">' +
          '<span class="nav-icon">' + item.icon + '</span>' +
          '<span class="nav-label">' + item.label + '</span>' +
          navHideBtn(item.id, item.label, true) +
          '<span class="nav-arrow' + (isOpen ? ' open' : '') + '" id="arrow-' + item.id + '">&#x276F;</span>' +
        '</button>' +
        '<div class="nav-submenu' + (isOpen ? ' open' : '') + '" id="sub-' + item.id + '">';

      (item.children || []).forEach(function (child) {
        if (child.churchOnly && localStorage.getItem('church') !== 'true') return;
        if (child.appOnly && !isAppShellUA()) return;   // D6: shown inside the iOS / Android app only
        var childActive = activePage === child.id ? ' active' : '';
        var clickAction;
        if (child.href && child.href.indexOf('#mbr-') === 0) {
          // Member portal tab — call showMemberTab if available (memberHome), else navigate to memberHome with tab param
          var tabKey = child.href.substring(5); // strip '#mbr-'
          clickAction = 'if(window.showMemberTab){window.showMemberTab(\'' + tabKey + '\',this);}else{window.location.href=\'/memberHome?tab=' + tabKey + '\';}';
        } else if (child.target === '_blank') {
          // Opens elsewhere (e.g. the public Guess It page) without losing the portal session.
          clickAction = 'window.open(\'' + child.href + '\',\'_blank\',\'noopener\')';
        } else {
          clickAction = 'window.location.href=\'' + child.href + '\'';
        }
        // Favorites: items with a real route can be starred. Member-portal tabs
        // (#mbr-…) become a /memberHome?tab=… URL so the shortcut works anywhere.
        var favHref = (child.href && child.href.indexOf('#mbr-') === 0)
          ? ('/memberHome?tab=' + child.href.substring(5))
          : (child.href || '');
        var favStar = (favHref && favHref.charAt(0) === '/')
          ? '<span class="fav-star" title="Add to favorites" onclick="event.stopPropagation();event.preventDefault();window.CGP_toggleFavorite(this);">&#x2606;</span>'
          : '';
        html += '<button class="nav-sub-btn' + childActive + '"' +
          ' data-fav-id="' + favAttr(child.id) + '"' +
          ' data-fav-label="' + favAttr(child.label) + '"' +
          ' data-fav-href="' + favAttr(favHref) + '"' +
          ' data-fav-icon="' + favAttr(child.icon || '&#x2022;') + '"' +
          ' onclick="' + clickAction + '">' +
          '<span class="sub-icon">' + (child.icon || '&#x2022;') + '</span>' +
          '<span class="nav-sub-text">' + child.label + '</span>' +
          favStar +
          navHideBtn(child.id, child.label, false) +
        '</button>';
      });

      html += '</div></div>';
    });

    // ── Synchronous role filter (before session.js async fetch completes) ──
    // Reads localStorage.role so Member users never see sections they lack access to,
    // even during the brief window before session.js's applyRoleNavFilter() runs.
    var ROLE_ALLOWED = {
      'SuperAdmin': ['admin', 'accounting', 'general', 'more', 'members', 'activity', 'pastor'],
      // Admin: Accounting only when the permission map grants it (session.js shows it then).
      'Admin':      ['admin', 'general', 'more', 'members', 'activity', 'pastor'],
      'Accountant': ['accounting', 'general', 'more', 'admin', 'members', 'activity', 'pastor'],
      'User':       ['general', 'more', 'members', 'activity', 'pastor'],
      'Member':     ['general', 'more', 'members', 'activity'],
      'Limited':    ['general', 'pastor'],
      'Church':     ['admin', 'pastor']
    };
    var localRole   = (localStorage.getItem('role') || '').trim();
    var isChurchRole = (localStorage.getItem('church') === 'true');
    // Unknown / blank / missing role → MOST-RESTRICTIVE default (only General + Help,
    // matching session.js's unknown-role fallback). This guarantees accounting
    // (Income/Expense/Bank Import/Pledges/Reports/Donation/Payroll), admin, and other
    // privileged sections stay hidden until session.js applies the authoritative
    // role/permission filter — never the previous "skip filtering, show everything".
    var allowedSecs = ROLE_ALLOWED[localRole] || ['general', 'help'];
    // Always apply (allowedSecs is never undefined now).
    if (allowedSecs) {
      var tmpDiv = document.createElement('div');
      tmpDiv.innerHTML = html;
      tmpDiv.querySelectorAll('.nav-item').forEach(function (navItem) {
        var btn = navItem.querySelector('.nav-item-btn');
        if (!btn) return;
        var m = (btn.getAttribute('onclick') || '').match(/\w+\('([^']+)'/);
        if (!m) return;
        if (allowedSecs.indexOf(m[1]) === -1) navItem.style.display = 'none';
      });
      // Hide church-owner-only sub-items (Stripe, WhatsApp, NTAG Login) for all
      // non-Church roles immediately. session.js enforces this too, but this prevents
      // a flash. /ntagAccess is gated server-side by RoleGuard.requireChurch.
      if (!isChurchRole) {
        tmpDiv.querySelectorAll('.nav-sub-btn').forEach(function (btn) {
          var oc = btn.getAttribute('onclick') || '';
          if (oc.indexOf('/stripeIntegration')  !== -1 ||
              oc.indexOf('/whatsappIntegration') !== -1 ||
              oc.indexOf('/ntagAccess')          !== -1) {
            btn.style.display = 'none';
          }
        });
      }
      // Church logins: within Accounting show ONLY the Payroll sub-item (session.js hides the
      // section for them anyway). Admin no longer gets this rule (2026-11-06): what an Admin
      // sees inside Accounting is decided by the saved permissions alone (session.js).
      if (isChurchRole) {
        var acctSub = tmpDiv.querySelector('#sub-accounting');
        if (acctSub) {
          acctSub.querySelectorAll('.nav-sub-btn').forEach(function (b) {
            var oc = b.getAttribute('onclick') || '';
            if (oc.indexOf('/payroll') === -1) b.style.display = 'none';
          });
        }
      }
      html = tmpDiv.innerHTML;
    }

    navEl.innerHTML = html;

    // Clicking anything in the main nav (a section header or a non-favorite
    // sub-item) clears the Favorite-navigation intent, so normal sections open
    // as usual. Bound once — navEl persists across re-renders.
    if (!navEl.__favIntentBound) {
      navEl.addEventListener('click', function (e) {
        if (e.target.closest && e.target.closest('#favNavItem')) return;  // favorites handle their own intent
        try { localStorage.removeItem('CGP_NAV_INTENT'); } catch (err) {}
      }, true);
      navEl.__favIntentBound = true;
    }

    // Build the Favorites section (top of nav) + sync star states.
    CGP_syncFavUI();
  }

  /* ── Favorites ───────────────────────────────────────────────────────
   * A per-account shortcut section pinned to the top of the sidebar. The
   * original menu is never modified — favorites are a parallel list that
   * mirrors selected sub-items. Visibility honours the same permission/role
   * filtering as the main nav: only favorites that map to a currently-visible
   * menu sub-item are shown. */
  function favAttr(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/"/g, '&quot;')
      .replace(/</g, '&lt;').replace(/>/g, '&gt;');
  }
  function favIsFav(id) {
    var list = window.CGP_FAVORITES || [];
    for (var i = 0; i < list.length; i++) if (list[i] && list[i].pageId === id) return true;
    return false;
  }
  // A favorite is shown only if its source menu item exists and is visible
  // (not hidden by role/permission filtering). Excludes the Favorites section itself.
  function favIsAllowed(pageId) {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl) return false;
    var btn = navEl.querySelector('.nav-item:not(#favNavItem) .nav-sub-btn[data-fav-id="' + pageId + '"]');
    if (btn) {
      // Nav-item favorite: visible only when its source nav item is visible.
      if (btn.style.display === 'none') return false;
      if (navHideCovers(pageId)) return false;   // hidden by this login's own Customize menu (2026-12-13)
      var sec = btn.closest('.nav-item');
      if (sec && sec.style.display === 'none') return false;
      return true;
    }
    // No nav source. Nav-item ids look like "section/item" (no leading slash);
    // a leading-slash pageId is an in-page subsection/route favorite — show it,
    // but honour its stored permission key so inaccessible ones stay hidden.
    if (String(pageId).charAt(0) === '/') {
      var fav = (window.CGP_FAVORITES || []).filter(function (f) { return f && f.pageId === pageId; })[0];
      if (fav && fav.perm && window.CGP_can && !window.CGP_can(fav.perm)) return false;
      return true;
    }
    // A nav-item favorite whose source is currently hidden (role/permission) → hide.
    return false;
  }
  function renderFavoritesSection() {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl) return;

    // Church accounts do not get a Favorites section (owner-only nav is Admin only).
    if (localStorage.getItem('church') === 'true') {
      var favChurch = document.getElementById('favNavItem');
      if (favChurch) favChurch.remove();
      return;
    }

    // Favorites permission OFF → no Favorites section at all.
    if (window.CGP_FAV_ENABLED === false) {
      var favDenied = document.getElementById('favNavItem');
      if (favDenied) favDenied.remove();
      return;
    }

    // Only show Favorites on the standard shell nav (where source items carry
    // data-fav-id). Pages with a custom nav (e.g. member portal) are left alone.
    var hasSource = navEl.querySelector('.nav-item:not(#favNavItem) .nav-sub-btn[data-fav-id]');
    if (!hasSource) {
      var stale = document.getElementById('favNavItem');
      if (stale) stale.remove();
      return;
    }

    var favItem = document.getElementById('favNavItem');
    if (!favItem) {
      favItem = document.createElement('div');
      favItem.className = 'nav-item';
      favItem.id = 'favNavItem';
      // Default collapsed (no 'open'); auto-open logic below decides. The header
      // toggle records a manual override so auto-open won't fight the user.
      favItem.innerHTML =
        '<button class="nav-item-btn" onclick="' +
          'var p=document.getElementById(\'favNavItem\');if(p)p.dataset.userToggled=\'1\';' +
          'var s=document.getElementById(\'sub-fav\');var a=document.getElementById(\'arrow-fav\');' +
          'if(s)s.classList.toggle(\'open\');if(a)a.classList.toggle(\'open\');">' +
          '<span class="nav-icon">&#x2B50;</span>' +
          '<span class="nav-label">Favorites</span>' +
          '<span class="nav-arrow" id="arrow-fav">&#x276F;</span>' +
        '</button>' +
        '<div class="nav-submenu" id="sub-fav"></div>';
    }
    // Always keep it as the first nav item, and visible (role/church nav filters
    // hide unknown sections — Favorites must survive that since it runs after them).
    if (navEl.firstChild !== favItem) navEl.insertBefore(favItem, navEl.firstChild);
    favItem.style.display = '';

    var activePage = (window.CGP_PAGE && window.CGP_PAGE.activePage) || '';
    var curPath    = window.location.pathname;
    var favs = (window.CGP_FAVORITES || []).filter(function (f) { return f && favIsAllowed(f.pageId); });
    var sub  = document.getElementById('sub-fav');
    if (!sub) return;

    // A favorite is "current" when its route matches the page path (covers in-page
    // subsection favorites whose pageId is a route) OR its nav id matches the active
    // page (covers plain nav-item favorites) — the same active logic as the main nav.
    function favIsCurrent(f) {
      return (f.href && f.href === curPath) || (f.pageId && f.pageId === activePage);
    }
    // Favorite-driven navigation: set when the user clicks a Favorite item, so we can
    // keep ONLY Favorites open after navigation/refresh (persisted in localStorage).
    var favMode = false;
    try { favMode = localStorage.getItem('CGP_NAV_INTENT') === 'fav:' + curPath; } catch (e) {}
    favMode = favMode && favs.some(favIsCurrent);

    if (!favs.length) {
      sub.innerHTML = '<div class="nav-fav-empty">No favorites added yet.</div>';
    } else {
      sub.innerHTML = favs.map(function (f) {
        var icon = f.icon || '&#x2022;';
        var active = favIsCurrent(f) ? ' active' : '';
        return '<button class="nav-sub-btn' + active + '"' +
          ' data-fav-id="' + favAttr(f.pageId) + '"' +
          ' data-fav-label="' + favAttr(f.label) + '"' +
          ' data-fav-href="' + favAttr(f.href) + '"' +
          ' data-fav-icon="' + favAttr(icon) + '"' +
          ' onclick="window.CGP_navFavorite(\'' + favAttr(f.href) + '\')">' +
          '<span class="sub-icon">' + icon + '</span>' +
          '<span class="nav-sub-text">' + favAttr(f.label) + '</span>' +
          '<span class="fav-star on" title="Remove from favorites" onclick="event.stopPropagation();event.preventDefault();window.CGP_toggleFavorite(this);">&#x2605;</span>' +
        '</button>';
      }).join('');
    }

    var sm = document.getElementById('sub-fav');
    var ar = document.getElementById('arrow-fav');

    if (favMode) {
      // Arrived via a Favorite → keep Favorites open and collapse every other section.
      favItem.dataset.userToggled = '';
      if (sm) sm.classList.add('open');
      if (ar) ar.classList.add('open');
      navEl.querySelectorAll('.nav-item:not(#favNavItem) .nav-submenu.open')
        .forEach(function (el) { el.classList.remove('open'); });
      navEl.querySelectorAll('.nav-item:not(#favNavItem) .nav-arrow.open')
        .forEach(function (el) { el.classList.remove('open'); });
    } else if (favItem.dataset.userToggled !== '1') {
      // Otherwise mirror the main sections: auto-open when on a favorited page.
      var autoOpen = favs.some(favIsCurrent);
      if (sm) sm.classList.toggle('open', autoOpen);
      if (ar) ar.classList.toggle('open', autoOpen);
    }
  }
  function updateFavStars() {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl) return;
    navEl.querySelectorAll('.nav-item:not(#favNavItem) .nav-sub-btn[data-fav-id]').forEach(function (btn) {
      var st = btn.querySelector('.fav-star');
      if (!st) return;
      var on = favIsFav(btn.getAttribute('data-fav-id'));
      st.classList.toggle('on', on);
      st.innerHTML = on ? '&#x2605;' : '&#x2606;';
      st.title = on ? 'Remove from favorites' : 'Add to favorites';
    });
  }
  function CGP_syncFavUI() {
    // Hide every "add to favorites" star (and any other fav UI) when the
    // Favorites permission is off — a single body class drives the CSS.
    if (document.body) {
      document.body.classList.toggle('cgp-fav-off', window.CGP_FAV_ENABLED === false);
    }
    renderFavoritesSection();
    updateFavStars();
    if (window.CGP_initInlineFavorites) window.CGP_initInlineFavorites();
    navHideSync();   // personal hide / show of menu sections and items (2026-12-13)
  }
  window.CGP_syncFavUI = CGP_syncFavUI;

  /* ── Hide / show menu sections and items (2026-12-13) ─────────────────────
   * A Staff Portal login can hide a whole section (its header and everything in
   * it) or single items inside a section, and bring them back from "Customize
   * menu" at the foot of the menu, which lists everything that login has hidden.
   * It is a personal display choice, saved PER LOGIN on the server
   * (/api/nav-hidden: church + that login's own username) so it follows the
   * person to another device and never touches anyone else's menu, whatever
   * their role.
   *
   * It is NOT a permission: roles, the Permissions screen and the plan decide
   * what the menu may contain exactly as before (session.js, inline
   * style.display), and a hidden page still opens by its address. This code only
   * ever ADDS the class cgp-nav-hid (display:none) to something already in the
   * menu, so it can never reveal an item those rules removed. The server answers
   * enabled:false for Member Portal, Kids Portal, temporary and NTAG sessions,
   * and nothing is drawn for them.
   *
   * A hidden thing is GONE from the menu on every page — never greyed out and
   * never clickable. The only place it appears is the Customize menu list.
   * (Until 2026-12-13 22:30 the list did not exist: Customize mode showed hidden
   * things dimmed in place, still clickable, and only the small eye — not the
   * name — brought them back.) */
  var NAV_HIDE = { enabled: false, ids: [], open: false, loaded: false, rev: 0, saving: null, queued: false };
  var NAV_EYE_OFF = '<svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 3l18 18"/><path d="M10.6 5.1A10.9 10.9 0 0 1 12 5c6 0 10 7 10 7a17.6 17.6 0 0 1-3.2 3.9M6.5 6.6C3.7 8.4 2 12 2 12s4 7 10 7c1.6 0 3-.4 4.3-1"/><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/></svg>';
  var NAV_DIRTY_MS = 15000;   // how long an unconfirmed choice in this browser is trusted over the server's answer

  function navHideBtn(id, label, isSection) {
    return '<span class="nav-hide-btn" role="button" tabindex="-1" data-hide-id="' + favAttr(id) + '" data-hide-label="' + favAttr(label) + '"' +
      ' data-hide-section="' + (isSection ? '1' : '0') + '">' + NAV_EYE_OFF + '</span>';
  }
  function navHideKey() {
    var who = '';
    try { who = (localStorage.getItem('username') || '') + '|' + (localStorage.getItem('clientId') || ''); } catch (e) {}
    return 'CGP_NAV_HIDDEN:' + who;
  }
  function navHideIs(id) { return NAV_HIDE.ids.indexOf(id) !== -1; }
  /** True when this login has hidden the item itself or the section it sits in. */
  function navHideCovers(pageId) {
    if (!NAV_HIDE.enabled || !pageId) return false;
    var id = String(pageId);
    return navHideIs(id) || (id.indexOf('/') > 0 && navHideIs(id.split('/')[0]));
  }
  function navHideCache(dirty) {
    try { localStorage.setItem(navHideKey(), JSON.stringify({ enabled: NAV_HIDE.enabled, hidden: NAV_HIDE.ids, dirtyAt: dirty ? Date.now() : 0 })); } catch (e) {}
  }
  function navHideRedraw() { if (window.CGP_syncFavUI) window.CGP_syncFavUI(); else navHideSync(); }

  /** The server's answer. Ignored when the person has changed something since the request was sent. */
  function navHideAccept(data, rev) {
    if (!data || rev !== NAV_HIDE.rev) return;
    NAV_HIDE.enabled = !!data.enabled;
    NAV_HIDE.ids = Array.isArray(data.hidden) ? data.hidden.slice() : [];
    NAV_HIDE.loaded = true;
    if (!NAV_HIDE.enabled) NAV_HIDE.open = false;
    navHideCache(false);
    navHideRedraw();
  }
  function navHideFetch() {
    var rev = NAV_HIDE.rev;
    return fetch('/api/nav-hidden', { headers: { 'Accept': 'application/json' }, cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (d) { if (!NAV_HIDE.saving) navHideAccept(d, rev); })
      .catch(function () {});
  }
  function navHideLoad() {
    if (!document.getElementById('sidebarNav')) return;
    var cached = null;
    try { cached = JSON.parse(localStorage.getItem(navHideKey()) || 'null'); } catch (e) {}
    // Last known answer first, so a hidden section does not flash on every page load.
    if (cached && cached.enabled && Array.isArray(cached.hidden)) { NAV_HIDE.enabled = true; NAV_HIDE.ids = cached.hidden.slice(); navHideSync(); }
    // A choice made a moment ago on the previous page may not have reached the server before that
    // page was left. Send it again (the whole list, so repeating it is harmless) instead of
    // letting the server's older answer undo it.
    if (cached && cached.enabled && cached.dirtyAt && Date.now() - cached.dirtyAt < NAV_DIRTY_MS) navHideSave();
    else navHideFetch();
  }
  /** Saves the whole list. One request at a time; a change made meanwhile is sent when it returns. */
  function navHideSave() {
    if (NAV_HIDE.saving) { NAV_HIDE.queued = true; return NAV_HIDE.saving; }
    var rev = NAV_HIDE.rev;
    NAV_HIDE.saving = fetch('/api/nav-hidden', { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
                                                  body: JSON.stringify({ set: NAV_HIDE.ids }) })
      .then(function (r) { return r.ok ? r.json() : null; })
      .catch(function () { return null; })
      .then(function (d) {
        NAV_HIDE.saving = null;
        if (NAV_HIDE.queued) { NAV_HIDE.queued = false; navHideSave(); return; }
        if (d) navHideAccept(d, rev);
        else navHideFetch();   // the save was refused or lost: show what the server really holds
      });
    return NAV_HIDE.saving;
  }
  /** Applies a new list at once on this page, tells this browser's other tabs, then saves it. */
  function navHideCommit(ids) {
    if (!NAV_HIDE.enabled) return;
    NAV_HIDE.ids = ids.filter(function (x, i) { return x && ids.indexOf(x) === i; });
    NAV_HIDE.rev++;
    navHideCache(true);
    navHideRedraw();
    navHideSave();
  }
  window.CGP_navHiddenIds = function () { return NAV_HIDE.ids.slice(); };

  // ── What is in the menu, as roles and permissions left it ──
  function navHideShown(el) { return !!el && el.style.display !== 'none'; }
  function navHideSections() {
    var navEl = document.getElementById('sidebarNav'), out = [];
    if (!navEl) return out;
    navEl.querySelectorAll('.nav-item[data-nav-id]').forEach(function (sec) {
      var ctl = sec.querySelector(':scope > .nav-item-btn .nav-hide-btn'), iconEl = sec.querySelector(':scope > .nav-item-btn .nav-icon');
      var items = [];
      sec.querySelectorAll('.nav-sub-btn[data-fav-id]').forEach(function (btn) {
        var c = btn.querySelector('.nav-hide-btn');
        items.push({ id: btn.getAttribute('data-fav-id'), el: btn, label: c ? c.getAttribute('data-hide-label') : '', allowed: navHideShown(btn) });
      });
      out.push({ id: sec.getAttribute('data-nav-id'), el: sec, label: ctl ? ctl.getAttribute('data-hide-label') : '', icon: iconEl ? iconEl.innerHTML : '',
                 allowed: navHideShown(sec), items: items });
    });
    return out;
  }
  function navHideTitle(s) { return String(s || '').toLowerCase().replace(/(^|[\s&\/-])([a-z])/g, function (m, a, b) { return a + b.toUpperCase(); }); }

  // ── Actions ──
  function navHideAskHide(id) {
    if (!NAV_HIDE.enabled || !id || navHideIs(id)) return;
    var sec = navHideSections().filter(function (s) { return s.id === id; })[0];
    if (!sec) { navHideCommit(NAV_HIDE.ids.concat([id])); return; }             // a single item: hidden at once
    var n = sec.items.filter(function (i) { return i.allowed; }).length, name = navHideTitle(sec.label);
    navHideConfirm('Hide ' + name + '?',
      'The ' + name + ' section and ' + (n === 1 ? 'its 1 item' : 'all ' + n + ' of its items') + ' will be removed from your menu on every page. ' +
      'Only your own menu changes: your access stays the same, and nobody else is affected. You can bring it back at any time from Customize menu at the foot of the menu.',
      'Hide section').then(function (yes) { if (yes) navHideCommit(NAV_HIDE.ids.concat([id])); });
  }
  function navHideShowItem(id) { navHideCommit(NAV_HIDE.ids.filter(function (x) { return x !== id; })); }
  function navHideShowSection(id) {
    var sec = navHideSections().filter(function (s) { return s.id === id; })[0];
    var inside = sec ? sec.items.map(function (i) { return i.id; }).filter(navHideIs) : [];
    var name = navHideTitle(sec ? sec.label : id);
    navHideConfirm('Show ' + name + ' again?',
      'The ' + name + ' section goes back to its usual place in your menu' +
      (inside.length ? ', together with the ' + (inside.length === 1 ? '1 item' : inside.length + ' items') + ' in it that you had hidden separately.' : ' with all of its items.'),
      'Show section').then(function (yes) {
        if (yes) navHideCommit(NAV_HIDE.ids.filter(function (x) { return x !== id && inside.indexOf(x) === -1; }));
      });
  }
  function navHideShowAll() {
    navHideConfirm('Show everything again?', 'Every section and item you have hidden goes back into your menu.', 'Show all')
      .then(function (yes) { if (yes) navHideCommit([]); });
  }

  /** A small yes / no box. Resolves true only when the person presses the confirming button. */
  function navHideConfirm(title, text, yesLabel) {
    return new Promise(function (resolve) {
      var old = document.getElementById('cgpNavConfirm'); if (old) old.remove();
      var back = document.activeElement;
      var box = document.createElement('div');
      box.id = 'cgpNavConfirm'; box.className = 'cgp-nav-confirm';
      box.setAttribute('role', 'dialog'); box.setAttribute('aria-modal', 'true'); box.setAttribute('aria-labelledby', 'cgpNavConfirmTitle');
      box.innerHTML = '<div class="cgp-nav-confirm-box"><h2 id="cgpNavConfirmTitle"></h2><p></p>' +
        '<div class="cgp-nav-confirm-actions"><button type="button" class="cgp-nav-confirm-no">Cancel</button><button type="button" class="cgp-nav-confirm-yes"></button></div></div>';
      box.querySelector('h2').textContent = title;
      box.querySelector('p').textContent = text;
      var yes = box.querySelector('.cgp-nav-confirm-yes'), no = box.querySelector('.cgp-nav-confirm-no');
      yes.textContent = yesLabel;
      function done(answer) {
        document.removeEventListener('keydown', onKey, true);
        box.remove();
        if (back && back.focus && document.contains(back)) { try { back.focus(); } catch (e) {} }
        resolve(answer);
      }
      function onKey(e) {
        if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); done(false); }
        else if (e.key === 'Tab') { e.preventDefault(); (document.activeElement === yes ? no : yes).focus(); }   // keep the keyboard inside the box
      }
      yes.addEventListener('click', function () { done(true); });
      no.addEventListener('click', function () { done(false); });
      box.addEventListener('mousedown', function (e) { if (e.target === box) done(false); });
      document.addEventListener('keydown', onKey, true);
      document.body.appendChild(box);
      no.focus();   // the safe answer is the one under Enter
    });
  }

  // ── Drawing ──
  function navHideSync() {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl) return;
    var sections = navHideSections();
    var on = NAV_HIDE.enabled && sections.some(function (s) { return s.items.length > 0; });
    navEl.classList.toggle('cgp-nav-can-hide', on);
    navEl.classList.toggle('cgp-nav-edit', on && NAV_HIDE.open);
    var hiddenSections = [], hiddenItems = [];
    function eye(el, label, isSection) {
      var ctl = isSection ? el.querySelector(':scope > .nav-item-btn .nav-hide-btn') : el.querySelector('.nav-hide-btn');
      if (!ctl) return;
      var text = 'Hide ' + navHideTitle(label) + (isSection ? ' section' : '') + ' from your menu';
      ctl.title = text; ctl.setAttribute('aria-label', text);
      ctl.tabIndex = (on && NAV_HIDE.open) ? 0 : -1;
    }
    sections.forEach(function (sec) {
      var secHidden = on && navHideIs(sec.id);
      sec.el.classList.toggle('cgp-nav-hid', secHidden);
      sec.el.classList.remove('cgp-nav-dim');
      eye(sec.el, sec.label, true);
      // Listed only when the menu would otherwise show it to this login.
      if (secHidden && sec.allowed) hiddenSections.push(sec);
      sec.items.forEach(function (it) {
        var itHidden = on && navHideIs(it.id);
        it.el.classList.toggle('cgp-nav-hid', itHidden);
        it.el.classList.remove('cgp-nav-dim');
        eye(it.el, it.label, false);
        if (itHidden && it.allowed && sec.allowed) hiddenItems.push({ item: it, section: sec, sectionHidden: secHidden });
      });
    });
    var count = hiddenSections.length + hiddenItems.length;

    var row = document.getElementById('navCustomizeItem');
    if (!on) { if (row) row.remove(); return; }
    if (!row) {
      row = document.createElement('div');
      row.className = 'nav-item nav-customize';
      row.id = 'navCustomizeItem';
      row.innerHTML = '<button type="button" class="nav-customize-btn" id="navCustomizeBtn" aria-controls="navCustomizePanel"></button><div class="nav-cz-panel" id="navCustomizePanel"></div>';
      row.querySelector('#navCustomizeBtn').addEventListener('click', function () {
        NAV_HIDE.open = !NAV_HIDE.open; navHideSync();
        if (NAV_HIDE.open) { try { row.scrollIntoView({ block: 'nearest' }); } catch (e) {} }
      });
      row.querySelector('#navCustomizePanel').addEventListener('click', function (e) {
        var b = e.target.closest && e.target.closest('button'); if (!b) return;
        if (b.hasAttribute('data-show-section')) navHideShowSection(b.getAttribute('data-show-section'));
        else if (b.hasAttribute('data-show-item')) navHideShowItem(b.getAttribute('data-show-item'));
        else if (b.hasAttribute('data-show-all')) navHideShowAll();
        else if (b.hasAttribute('data-cz-done')) { NAV_HIDE.open = false; navHideSync(); var cb = document.getElementById('navCustomizeBtn'); if (cb) cb.focus(); }
      });
    }
    if (navEl.lastChild !== row) navEl.appendChild(row);   // always last, whatever order the role gives the sections
    row.style.display = '';                               // the role filters hide what they do not know
    var btn = row.querySelector('#navCustomizeBtn');
    btn.innerHTML = '<span class="nav-icon">&#x2699;</span><span class="nav-label">Customize menu</span>' +
      (count ? '<span class="nav-hidden-count">' + count + ' hidden</span>' : '') + '<span class="nav-cz-caret" aria-hidden="true">' + (NAV_HIDE.open ? '&#x25B4;' : '&#x25BE;') + '</span>';
    btn.setAttribute('aria-expanded', NAV_HIDE.open ? 'true' : 'false');
    btn.title = 'Hide or show sections and items in your own menu';

    var panel = row.querySelector('#navCustomizePanel');
    panel.hidden = !NAV_HIDE.open;
    if (!NAV_HIDE.open) { panel.innerHTML = ''; return; }
    var html = '<div class="nav-cz-title">Hidden from your menu</div>';
    if (!count) html += '<div class="nav-cz-empty">Nothing is hidden.</div>';
    if (hiddenSections.length) {
      html += '<div class="nav-cz-group">Sections</div>';
      hiddenSections.forEach(function (sec) {
        var n = sec.items.filter(function (i) { return i.allowed; }).length;
        html += '<div class="nav-cz-row"><span class="nav-cz-name"><span class="nav-cz-icon" aria-hidden="true">' + sec.icon + '</span><b>' + favAttr(navHideTitle(sec.label)) + '</b>' +
          '<small>whole section, ' + n + (n === 1 ? ' item' : ' items') + '</small></span>' +
          '<button type="button" class="nav-cz-show" data-show-section="' + favAttr(sec.id) + '" aria-label="Show the ' + favAttr(navHideTitle(sec.label)) + ' section again">Show</button></div>';
      });
    }
    if (hiddenItems.length) {
      html += '<div class="nav-cz-group">Single items</div>';
      hiddenItems.forEach(function (h) {
        html += '<div class="nav-cz-row"><span class="nav-cz-name"><b>' + favAttr(h.item.label) + '</b>' +
          '<small>in ' + favAttr(navHideTitle(h.section.label)) + (h.sectionHidden ? ' (section also hidden)' : '') + '</small></span>' +
          '<button type="button" class="nav-cz-show" data-show-item="' + favAttr(h.item.id) + '" aria-label="Show ' + favAttr(h.item.label) + ' again">Show</button></div>';
      });
    }
    html += '<div class="nav-cz-actions">' + (count > 1 ? '<button type="button" class="nav-cz-all" data-show-all="1">Show all</button>' : '') +
      '<button type="button" class="nav-cz-done" data-cz-done="1">Done</button></div>' +
      '<div class="nav-cz-help">To hide something, click the eye beside a section or an item in the menu above. This changes only your own menu, not your permissions.</div>';
    panel.innerHTML = html;
  }
  // One listener for every eye, in the capture phase so the click never reaches the menu button under it.
  function navHideBind() {
    var navEl = document.getElementById('sidebarNav');
    if (!navEl || navEl.__navHideBound) return;
    navEl.__navHideBound = true;
    navEl.addEventListener('click', function (e) {
      var ctl = e.target.closest && e.target.closest('.nav-hide-btn');
      if (!ctl) return;
      e.stopPropagation(); e.preventDefault();
      navHideAskHide(ctl.getAttribute('data-hide-id'));
    }, true);
    navEl.addEventListener('keydown', function (e) {
      var ctl = e.target.closest && e.target.closest('.nav-hide-btn');
      if (!ctl || (e.key !== 'Enter' && e.key !== ' ')) return;
      e.stopPropagation(); e.preventDefault();
      navHideAskHide(ctl.getAttribute('data-hide-id'));
    }, true);
    // The same login in another tab of this browser: follow its choice at once.
    window.addEventListener('storage', function (e) {
      if (e.key !== navHideKey() || !e.newValue || NAV_HIDE.saving) return;
      try {
        var d = JSON.parse(e.newValue);
        if (d && d.enabled && Array.isArray(d.hidden)) { NAV_HIDE.enabled = true; NAV_HIDE.ids = d.hidden.slice(); NAV_HIDE.rev++; navHideRedraw(); }
      } catch (err) {}
    });
    // Coming back to a page that was left open (or after a change on another device): ask again.
    var lastAsk = Date.now();
    function again() {
      if (document.visibilityState === 'hidden' || NAV_HIDE.saving || Date.now() - lastAsk < 5000) return;
      lastAsk = Date.now(); navHideFetch();
    }
    document.addEventListener('visibilitychange', again);
    window.addEventListener('focus', again);
    window.addEventListener('pageshow', function (e) { if (e.persisted) { lastAsk = 0; again(); } });   // Back / Forward from the browser's page cache
  }

  // ── Generic favorites API ───────────────────────────────────────────────
  // pageId/label/href/icon/perm. Works for any favoritable thing — a nav
  // sub-item OR an in-page subsection/card/tab/route — so new modules need no
  // bespoke code: just expose the descriptor.
  function favApplyList(list) {
    window.CGP_FAVORITES = Array.isArray(list) ? list : (window.CGP_FAVORITES || []);
    CGP_syncFavUI();
  }
  window.CGP_isFavorite = function (pageId) { return favIsFav(pageId); };
  window.CGP_addFavorite = function (fav) {
    if (window.CGP_FAV_ENABLED === false) return;          // permission off → no-op
    if (!fav || !fav.pageId) return;
    fetch('/api/favorites', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        pageId: fav.pageId, label: fav.label, href: fav.href,
        icon: fav.icon, perm: fav.perm || null
      })
    }).then(function (r) { return r.ok ? r.json() : null; }).then(favApplyList).catch(function () {});
  };
  window.CGP_removeFavorite = function (pageId) {
    if (!pageId) return;
    fetch('/api/favorites?pageId=' + encodeURIComponent(pageId), { method: 'DELETE' })
      .then(function (r) { return r.ok ? r.json() : null; }).then(favApplyList).catch(function () {});
  };

  // Navigate to a Favorite. Records the intent so the destination page keeps
  // ONLY the Favorites section open (and highlights the item) after navigation
  // and refresh — consistent with how main sections behave.
  window.CGP_navFavorite = function (href) {
    if (!href) return;
    try {
      var path = href.split('#')[0].split('?')[0];
      localStorage.setItem('CGP_NAV_INTENT', 'fav:' + path);
    } catch (e) {}
    window.location.href = href;
  };

  // Toggle from a sidebar nav star (reads the button's data-fav-* snapshot).
  window.CGP_toggleFavorite = function (starEl) {
    if (window.CGP_FAV_ENABLED === false) return;   // favorites disabled → no-op
    var btn = starEl && starEl.closest ? starEl.closest('.nav-sub-btn') : null;
    if (!btn) return;
    var id = btn.getAttribute('data-fav-id');
    if (!id) return;
    if (favIsFav(id)) {
      window.CGP_removeFavorite(id);
    } else {
      window.CGP_addFavorite({
        pageId: id,
        label:  btn.getAttribute('data-fav-label'),
        href:   btn.getAttribute('data-fav-href'),
        icon:   btn.getAttribute('data-fav-icon')
      });
    }
  };

  // ── Inline favorites (subsections / cards / tabs on any page) ────────────
  // Any element carrying class "cgp-fav-able" + data-fav-id/label/href/icon
  // (and optional data-fav-perm) gets a star toggle injected. Re-runs on every
  // CGP_syncFavUI so state + permission gating stay correct.
  function favReadEl(el) {
    return {
      pageId: el.getAttribute('data-fav-id'),
      label:  el.getAttribute('data-fav-label'),
      href:   el.getAttribute('data-fav-href'),
      icon:   el.getAttribute('data-fav-icon') || '&#x2B50;',
      perm:   el.getAttribute('data-fav-perm') || null
    };
  }
  window.CGP_initInlineFavorites = function (root) {
    var scope = root || document;
    var hosts = scope.querySelectorAll('.cgp-fav-able[data-fav-id]');
    hosts.forEach(function (host) {
      var fav = favReadEl(host);
      // Don't offer to favorite a subsection the user can't access.
      var accessible = !(fav.perm && window.CGP_can && !window.CGP_can(fav.perm));
      var star = host.querySelector('.cgp-inline-fav');
      if (!accessible || window.CGP_FAV_ENABLED === false) {
        if (star) star.style.display = 'none';
        if (!accessible && star) { star.remove(); }
        return;
      }
      if (!star) {
        star = document.createElement('span');
        star.className = 'fav-star cgp-inline-fav';
        star.addEventListener('click', function (e) {
          e.stopPropagation(); e.preventDefault();
          if (window.CGP_FAV_ENABLED === false) return;
          var f = favReadEl(host);
          if (favIsFav(f.pageId)) window.CGP_removeFavorite(f.pageId);
          else window.CGP_addFavorite(f);
        });
        host.appendChild(star);
      }
      star.style.display = '';
      var on = favIsFav(fav.pageId);
      star.classList.toggle('on', on);
      star.innerHTML = on ? '&#x2605;' : '&#x2606;';
      star.title = on ? 'Remove from favorites' : 'Add to favorites';
    });
  };

  function loadFavorites() {
    if (!document.getElementById('sidebarNav')) return;   // not an app-shell page
    if (localStorage.getItem('church') === 'true') return; // church accounts: no Favorites
    if (window.CGP_FAV_ENABLED === false) { CGP_syncFavUI(); return; } // permission off
    fetch('/api/favorites', { headers: { 'Accept': 'application/json' } })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (list) { if (list) { window.CGP_FAVORITES = list; CGP_syncFavUI(); favLoaded = true; starterFavorites(); } })
      .catch(function () {});
  }

  /* ── Starter Favorites (phase 12, 2026-12-07) ───────────────────────────────
   * A staff login with no favorites is offered a starter list once. Which pages go
   * in is decided here, because only the finished menu knows what this login can
   * open after roles, permissions and the plan: the ids below are tried in order
   * and the first six that are visible are sent. The server accepts only ids it
   * knows, uses its own labels and addresses, and remembers that the offer was
   * made, so a list the person later empties stays empty. */
  var favLoaded = false, navFinal = false, starterTried = false;
  var STARTER = [
    // pastoral: only for a login with Pastor's Corner switched on
    { id: 'pastor/library', pastor: true }, { id: 'more/follow-ups', pastor: true },
    { id: '/prayerRequest', perm: 'general.ministry.prayer', via: 'general/kids-ministry', pastor: true },
    { id: '/worshipPlanning', perm: 'general.ministry.worship', via: 'general/kids-ministry', pastor: true },
    // money
    { id: 'accounting/income' }, { id: 'accounting/expense' }, { id: 'accounting/bank-sync' }, { id: 'accounting/reports' },
    // children
    { id: '/kidsMinistry', perm: 'general.ministry.kids', via: 'general/kids-ministry' },
    // general
    { id: 'admin/family' }, { id: 'general/events' }, { id: 'general/attendance' }
  ];
  function navVisible(id) {
    var navEl = document.getElementById('sidebarNav');
    var btn = navEl && navEl.querySelector('.nav-item:not(#favNavItem) .nav-sub-btn[data-fav-id="' + id + '"]');
    if (!btn || btn.style.display === 'none') return false;
    var sec = btn.closest('.nav-item');
    return !(sec && sec.style.display === 'none');
  }
  function starterFavorites() {
    if (starterTried || !favLoaded || !navFinal) return;
    starterTried = true;
    if ((window.CGP_FAVORITES || []).length) return;
    if (window.CGP_FAV_ENABLED === false) return;
    if (localStorage.getItem('church') === 'true' || localStorage.getItem('role') === 'Member') return;
    try { if (sessionStorage.getItem('cgpFavStarter') === '1') return; sessionStorage.setItem('cgpFavStarter', '1'); } catch (e) {}
    var ids = [], perms = window.CGP_PERMS;
    var pastor = !!(perms && typeof perms === 'object' && perms.pastor === true);
    STARTER.forEach(function (s) {
      if (ids.length >= 6 || (s.pastor && !pastor)) return;
      // a page inside Ministry is offered only when Ministry itself is on the menu and its own permission allows it
      var ok = s.perm ? (navVisible(s.via) && !!window.CGP_can && window.CGP_can(s.perm)) : navVisible(s.id);
      if (ok) ids.push(s.id);
    });
    fetch('/api/favorites/starter', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ pageIds: ids }) })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (d) { if (d && Array.isArray(d.favorites) && d.favorites.length) favApplyList(d.favorites); })
      .catch(function () {});
  }
  // session.js calls this when roles, permissions and the plan have finished shaping the menu.
  window.CGP_navFinal = function () {
    navFinal = true;
    starterFavorites();
    try { document.dispatchEvent(new CustomEvent('cgp:nav-final')); } catch (e) {}
  };

  /* ── Inject sidebar HTML ─────────────────────────────────────────── */
  function injectSidebar() {
    var sidebar = document.getElementById('sidebar');
    if (!sidebar || sidebar.innerHTML.trim() !== '') return;
    sidebar.innerHTML =
      '<div class="sidebar-brand" onclick="window.location.href=(localStorage.getItem(\'role\')==\'Member\'?\'/memberHome\':\'/home\')" style="cursor:pointer;">' +
        '<div class="brand-icon" id="sidebarBrandIcon">CG</div>' +
        '<span class="brand-name" id="sidebarBrandName">Church Genius</span>' +
      '</div>' +
      '<div class="sidebar-user" onclick="window.location.href=(localStorage.getItem(\'role\')==\'Member\'?\'/memberHome\':\'/home\')"' +
        (localStorage.getItem('church') === 'true' ? ' style="display:none"' : '') + '>' +
        '<div class="user-avatar" id="sidebarUserAvatar">&#128100;</div>' +
        '<div class="user-info">' +
          '<div class="user-name" id="sidebarUserName">—</div>' +
          '<div class="user-role" id="sidebarUserRole">—</div>' +
        '</div>' +
        '<span class="user-chevron">&#9662;</span>' +
      '</div>' +
      '<nav class="sidebar-nav" id="sidebarNav"></nav>';
  }

  /* ── Inject standard topbar HTML ─────────────────────────────────── */
  function injectTopbar() {
    var cfg = window.CGP_PAGE || {};
    if (cfg.customTopbar) return;                       // home.html keeps its own topbar
    var topbar = document.getElementById('topbar');
    if (!topbar || topbar.innerHTML.trim() !== '') return;
    var title = cfg.pageTitle || '';
    topbar.innerHTML =
      '<div class="topbar-left" id="topbarLeft">' +
        '<button class="btn-toggle" onclick="toggleSidebar()" title="Menu" aria-label="Menu">&#9776;</button>' +
        '<span class="topbar-title" id="topbarTitle">' + title + '</span>' +
      '</div>' +
      '<div class="topbar-right" id="topbarRight">' +
        '<button class="tb-logout" onclick="logout ? logout() : (window.location.href=\'/login\')">Log out</button>' +
      '</div>';
  }

  /* ── Inject footer HTML ──────────────────────────────────────────── */
  function injectFooter() {
    var footer = document.getElementById('app-footer');
    if (!footer || footer.innerHTML.trim() !== '') return;
    var year = new Date().getFullYear();
    footer.innerHTML = '<span>&#169; ' + year + ' Church Genius LLC. All rights reserved.</span>' +
      ' <span class="footer-links">&middot; <a href="https://www.churchgeniuspro.com/privacy" target="_blank" rel="noopener">Privacy Policy</a>' +
      ' &middot; <a href="https://www.churchgeniuspro.com/terms" target="_blank" rel="noopener">Terms</a>' +
      ' &middot; <a href="/accountPrivacy">Account &amp; Privacy</a></span>';
  }

  /* ── Bootstrap on DOMContentLoaded ──────────────────────────────── */
  function bootstrap() {
    injectSidebar();
    injectTopbar();
    injectFooter();
    CGP_renderNav();
    loadFavorites();
    navHideBind();
    navHideLoad();

    // Sync brand name from localStorage immediately (before session.js fetch)
    var cn = localStorage.getItem('churchName');
    if (cn) {
      var brandEl = document.getElementById('brandName');
      if (brandEl) brandEl.textContent = cn;
      var sidebarBrand = document.getElementById('sidebarBrand');
      if (sidebarBrand) sidebarBrand.textContent = cn;
      var brandNameEl = document.querySelector('.brand-name');
      if (brandNameEl) brandNameEl.textContent = cn;
    }

    // Sync user name + role from localStorage immediately (session.js will
    // overwrite with authoritative values once the /api/session fetch completes)
    var isChurch = localStorage.getItem('church') === 'true';
    if (!isChurch) {
      var first    = (localStorage.getItem('firstName') || '').trim();
      var last     = (localStorage.getItem('lastName')  || '').trim();
      var fullName = last ? (first + ' ' + last).trim() : first;
      var role     = (localStorage.getItem('role') || '').trim();
      var nameEl   = document.getElementById('sidebarUserName');
      var roleEl   = document.getElementById('sidebarUserRole');
      if (nameEl && fullName) nameEl.textContent = fullName;
      if (roleEl && role)     roleEl.textContent = role;
    }

    loadAiAssistant();
    loadFamilyAvatar();
  }

  /* ── Load the shared family photo into the sidebar avatar ───────────────────
   * Every member of a family shares the same picture: the backend resolves one
   * representative, optimized thumbnail for the current user's family and we swap
   * the default 👤 icon for it. Falls back silently to the icon on any failure. */
  function loadFamilyAvatar() {
    // Church accounts hide the sidebar-user block entirely — skip the fetch.
    if (localStorage.getItem('church') === 'true') return;
    var el = document.getElementById('sidebarUserAvatar');
    if (!el) return;
    fetch('/api/family/avatar', { credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (d) {
        if (!d || !d.photo) return;                 // keep default icon
        var img = document.createElement('img');
        img.src = d.photo;
        img.alt = 'Family photo';
        img.style.cssText = 'width:100%;height:100%;object-fit:cover;display:block;border-radius:inherit;';
        el.innerHTML = '';
        el.appendChild(img);
      })
      .catch(function () { /* cosmetic only — ignore */ });
  }

  /* ── Load the global AI Search Assistant on every authenticated page ─────────
   * Ensures the shared voice engine is present, then the assistant component,
   * which self-injects its toolbar/search bar into the page content area. */
  function loadAiAssistant() {
    function present(src) {
      for (var i = 0; i < document.scripts.length; i++) {
        if (document.scripts[i].src && document.scripts[i].src.indexOf(src) !== -1) return true;
      }
      return false;
    }
    function add(src, id) {
      if (id && document.getElementById(id)) return;
      if (present(src)) return;
      var el = document.createElement('script'); el.src = src; if (id) el.id = id; el.defer = true;
      document.body.appendChild(el);
    }
    add('/table-export.js', 'table-export-script');   // Export CSV button above every data table (rows on screen only)
    add('/mobile-shell.js', 'mobile-shell-script');   // phone layout: bottom navigation + cards for wide tables (inert on desktop)
    add('/native-bridge.js', 'native-bridge-script'); // mobile app shell bridge (inert in a browser; see the file header)
    add('/ai-consent.js', 'ai-consent-script');       // App Store D6: AI data-sharing notices (inert in a browser)
    add('/devices.js', 'devices-script');             // "Signed-in devices" modal (opened from the notification bell)
    add('/voice-flags.js', 'voice-flags-script'); // per-church Voice feature gating (hides disabled buttons)
    add('/voice-openai.js', 'aa-voice');   // shared recorder engine (Voice/Converse)
    add('/ai-chat.js', 'ai-chat-script');  // Genius Assistant chat panel (attached by ai-assistant.js)
    add('/ai-assistant.js', 'aa-script');  // the assistant itself
    add('/temp-session.js', 'temp-session-script');  // temporary-access countdown banner (self-activates only for temp sessions)
    add('/ntag-session.js', 'ntag-session-script');  // NTAG restricted-access sidebar (self-activates only for NTAG sessions)
    add('/demo-trial.js', 'demo-trial-script');      // trial-account agreement popup (self-activates only for unaccepted demo logins)
    add('/product-tour.js', 'product-tour-script');  // first-login product tour (self-activates only for trial/demo STAFF logins that have not seen it)
    add('/trial-tips.js', 'trial-tips-script');      // feature-discovery tips (self-activates only for Trial staff logins; one small card at a time)
  }

  /* -- Export globals */
  window.onNavClick        = onNavClick;
  window.toggleSidebar     = toggleSidebar;
  window.CGP_renderNav     = CGP_renderNav;
  window.renderNav         = CGP_renderNav;
  window.CGP_MENU          = MENU;
  window.CGP_ROLE_SECTIONS = ROLE_SECTIONS;


  document.addEventListener('DOMContentLoaded', bootstrap);

})();
