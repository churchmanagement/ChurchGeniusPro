/* Phase 7 — step-by-step event creation and duplicate-an-event.
 *
 * The event form itself is unchanged: the same fields, the same readForm(),
 * validate() and saveEvent() in event.html. This file only decides which of the
 * existing sections are on screen. Sections carry data-wiz-step="1..4".
 *
 *   - New event      -> four steps with Back / Next.
 *   - Editing        -> the whole form on one page, as before.
 *   - "Show all on one page" turns the steps off; remembered in this browser.
 *   - Duplicate      -> the form pre-filled from another event as a NEW, unsaved
 *                       event. Nothing is created until Save, and the save goes
 *                       through the ordinary POST /api/events.
 */
(function () {
  'use strict';

  var STEPS = [
    { n: 1, label: 'Basics' },
    { n: 2, label: 'When & where' },
    { n: 3, label: 'Registration' },
    { n: 4, label: 'Host & details' }
  ];
  var PREF_KEY = 'cgpEventWizard';
  var current = 1;
  var copyOfName = null;

  /* 2026-12-08 — step 5, "Volunteers" (optional). It is not a form step: it shows the existing Volunteers
   * screen for this event in a tab. Offered only to logins that can open that screen (role, permission and
   * plan are checked by event.html, which asks the server for that screen once). Volunteers belong to a SAVED event:
   *   - new event  -> step 4 offers "Save and add volunteers"; the tab asks to save first;
   *   - editing    -> two tabs, "Event details" and "Volunteers".                                  */
  var VOL_STEP = 5;
  var volAllowed = false;      // may this login open /event-volunteers?
  var volOpen = false;         // the Volunteers tab is showing
  var volFrameFor = null;      // event id the frame is loaded for
  function currentEventId() {
    try { return typeof editingId !== 'undefined' && editingId != null ? editingId : null; } catch (e) { return null; }
  }
  function showVolunteers(on) {
    volOpen = !!on && volAllowed;
    render();
    if (volOpen) { var card = document.querySelector('.form-card'); if (card && card.scrollIntoView) card.scrollIntoView({ block: 'start' }); }
  }
  /** Saves the event through the ordinary saveEvent(), then opens the Volunteers tab if the save succeeded. */
  async function saveThenVolunteers() {
    var before = window.CGP_eventSavedAt || 0;
    await saveEvent();
    if ((window.CGP_eventSavedAt || 0) > before && currentEventId() != null) showVolunteers(true);
  }

  function $(id) { return document.getElementById(id); }
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function prefOff() {
    try { return localStorage.getItem(PREF_KEY) === 'off'; } catch (e) { return false; }
  }
  function setPref(off) {
    try { if (off) localStorage.setItem(PREF_KEY, 'off'); else localStorage.removeItem(PREF_KEY); } catch (e) { /* private mode */ }
  }
  function isEditing() {
    try { return typeof editingId !== 'undefined' && editingId != null; } catch (e) { return false; }
  }
  /** Steps apply to a new event only, and only if the person has not switched them off. */
  function active() { return !isEditing() && !prefOff(); }

  /* ── Per-step checks: the same rules validate() applies on Save ───────────── */
  function stepProblem(n) {
    if (n === 1) {
      if (!$('eventName').value.trim()) return 'Event name is required.';
    }
    if (n === 2) {
      var type = document.querySelector('input[name="eventType"]:checked').value;
      if (type === 'One Day') {
        if (!$('eventDate').value) return 'Event date is required for One Day events.';
      } else {
        var rows = document.querySelectorAll('.day-row');
        if (!rows.length) return 'Add at least one day.';
        for (var i = 0; i < rows.length; i++) {
          if (!rows[i].querySelector('.day-date').value) return 'All day rows need a date.';
        }
      }
    }
    return null;
  }
  /** First step before `target` that has a problem, or 0. */
  function firstBlocked(target) {
    for (var n = 1; n < target; n++) if (stepProblem(n)) return n;
    return 0;
  }

  function go(n) {
    if (n === VOL_STEP) {                                  // optional tab, not a form step
      if (!volAllowed) return;
      var stop = firstBlocked(STEPS.length + 1);
      if (stop && !isEditing()) { volOpen = false; current = stop; render(); showFeedback(stepProblem(stop), 'error'); return; }
      showFeedback('', '');
      showVolunteers(true);
      return;
    }
    volOpen = false;
    if (n > current) {
      var blocked = firstBlocked(n);
      if (blocked) {
        current = blocked;
        render();
        showFeedback(stepProblem(blocked), 'error');
        return;
      }
    }
    showFeedback('', '');
    current = Math.max(1, Math.min(STEPS.length, n));
    render();
    var card = document.querySelector('.form-card');
    if (card && card.scrollIntoView) card.scrollIntoView({ block: 'start' });
  }

  /* ── Review summary on the last step ──────────────────────────────────────── */
  function summaryHtml() {
    var d = readForm();
    var when;
    if (d.eventType === 'Multiple Days') {
      var days = (d.days || []).filter(function (x) { return x.eventDate; });
      when = days.length ? days[0].eventDate + ' – ' + days[days.length - 1].eventDate + ' (' + days.length + ' days)' : '—';
    } else {
      when = (d.eventDate || '—') + (d.startTime ? ', ' + d.startTime + (d.endTime ? '–' + d.endTime : '') : '');
    }
    var stateEl = $('state');
    var stateTxt = stateEl && stateEl.value ? stateEl.options[stateEl.selectedIndex].text.split(' ')[0] : '';
    var where = [d.address1, d.city, stateTxt].filter(Boolean).join(', ') || '—';
    var rows = [
      ['Event', d.eventName || '—'],
      ['When', when],
      ['Where', where],
      ['Fee', d.fee || 'Free'],
      ['Capacity', d.maxCapacity != null && !isNaN(d.maxCapacity) ? d.maxCapacity : 'Unlimited'],
      ['Registration closes', d.registrationEndDate || 'Not set']
    ];
    return '<div class="wiz-review-title">Check before you save</div>' +
      rows.map(function (r) {
        return '<div class="wiz-review-row"><span>' + esc(r[0]) + '</span><strong>' + esc(r[1]) + '</strong></div>';
      }).join('');
  }

  /* ── Rendering ────────────────────────────────────────────────────────────── */
  function render() {
    var on = active();
    var bar = $('wizBar'), review = $('wizReview');
    var back = $('wizBack'), next = $('wizNext'), save = $('saveBtn'), toggle = $('wizToggle');
    var editing = isEditing(), vol = volOpen && volAllowed;
    var eid = currentEventId();
    document.querySelectorAll('[data-wiz-step]').forEach(function (sec) {
      var n = parseInt(sec.getAttribute('data-wiz-step'), 10);
      sec.classList.toggle('wiz-hidden', vol || (on && n !== current));
    });
    // The Volunteers tab: the existing screen for this event, or "save first" for an event not saved yet.
    var volTab = $('evVolTab'), volFrame = $('evVolFrame'), volNeed = $('evVolNeedSave');
    if (volTab) {
      volTab.hidden = !vol;
      if (vol) {
        if (volNeed) volNeed.hidden = eid != null;
        if (volFrame) {
          volFrame.hidden = eid == null;
          if (eid != null && volFrameFor !== eid) { volFrameFor = eid; volFrame.src = '/event-volunteers?eventId=' + encodeURIComponent(eid) + '&embed=1'; }
        }
      }
    }
    if (eid == null) volFrameFor = null;
    if (bar) {
      // New event: the four steps (+ Volunteers). Editing: two tabs, only when Volunteers is available.
      var showBar = on || (editing && volAllowed);
      bar.hidden = !showBar;
      if (on) {
        bar.innerHTML = STEPS.map(function (s) {
          var cur = !vol && s.n === current;
          var cls = 'wiz-step' + (cur ? ' is-current' : (s.n < current || vol ? ' is-done' : ''));
          return '<button type="button" class="' + cls + '" onclick="CGP_eventWizard.go(' + s.n + ')"' +
            (cur ? ' aria-current="step"' : '') + '>' +
            '<span class="wiz-num">' + (s.n < current || vol ? '✓' : s.n) + '</span>' +
            '<span class="wiz-lbl">' + s.label + '</span></button>';
        }).join('') + (volAllowed ? volStepHtml(vol) : '');
      } else if (showBar) {
        bar.innerHTML = '<button type="button" class="wiz-step' + (vol ? ' is-done' : ' is-current') + '" onclick="CGP_eventWizard.details()"' + (vol ? '' : ' aria-current="step"') + '>'
          + '<span class="wiz-num">✎</span><span class="wiz-lbl">Event details</span></button>' + volStepHtml(vol);
      }
    }
    var last = current === STEPS.length;
    if (review) {
      review.hidden = !(on && last) || vol;
      if (on && last && !vol) review.innerHTML = summaryHtml();
    }
    if (back) back.hidden = !on || current === 1 || vol;
    if (next) next.hidden = !on || last || vol;
    if (save) {
      var hideSave = vol || (on && !last);
      save.style.display = hideSave ? 'none' : '';
      save.classList.toggle('wiz-off', hideSave);          // buttons.css forces display with !important; the class wins
    }
    var saveVol = $('saveVolBtn');
    if (saveVol) saveVol.hidden = !(volAllowed && !vol && !editing && (!on || last));   // new event, ready to save: save and go on to volunteers
    if (toggle) {
      toggle.hidden = isEditing();
      toggle.textContent = prefOff() ? 'Use step-by-step' : 'Show all on one page';
    }
    var title = $('formTitle');
    if (title) title.textContent = isEditing() ? 'Edit Event' : (copyOfName ? 'Duplicate Event' : 'Add Event');
  }

  function volStepHtml(vol) {
    return '<button type="button" class="wiz-step' + (vol ? ' is-current' : '') + '" onclick="CGP_eventWizard.go(' + VOL_STEP + ')"' + (vol ? ' aria-current="step"' : '')
      + ' title="Optional — choose roles and assign volunteers for this event">'
      + '<span class="wiz-num">' + VOL_STEP + '</span><span class="wiz-lbl">Volunteers <span style="font-weight:400;opacity:.8;">(optional)</span></span></button>';
  }

  /** Called by event.html whenever the form changes between new / edit. */
  function sync(opts) {
    if (opts && opts.reset) { current = 1; copyOfName = null; }
    volOpen = false;                       // a different event, or a fresh form: start on the details
    if (isEditing()) copyOfName = null;
    render();
  }

  function togglePref() {
    setPref(!prefOff());
    current = 1; volOpen = false;
    render();
  }

  /* ── Duplicate ────────────────────────────────────────────────────────────── */
  async function startCopy(id) {
    var src;
    try {
      src = await CGP_api('/api/events/' + encodeURIComponent(id));
    } catch (e) {
      showFeedback(CGP_errorMessage(e, 'Could not load the event to duplicate.'), 'error');
      return;
    }
    if (!src || !src.id) { showFeedback('Could not load the event to duplicate.', 'error'); return; }

    resetForm();                       // editingId = null: this is a new event
    var copy = Object.assign({}, src);
    copy.id = null;
    copy.eventName = ((src.eventName || 'Event') + ' (Copy)').slice(0, 200);
    copy.eventCode = '';               // a fresh code is generated below
    copy.eventDate = '';               // dates must be chosen again
    copy.registrationEndDate = '';
    copy.encryptedId = null;           // the copy gets its own public link on save
    copy.hasImage = false;
    copy.imageUrl = null;
    copy.days = Array.isArray(src.days)
      ? src.days.map(function (d) {
          return { eventDate: '', date: '', startTime: d.startTime, endTime: d.endTime, foodAvailable: d.foodAvailable };
        })
      : [];
    populateForm(copy);
    document.querySelectorAll('.day-row .day-date').forEach(function (el) { el.value = ''; });
    // populateForm clears the pending image; a copy has to send it explicitly,
    // because a new event has no stored image for the server to keep.
    pendingImageData = src.imageData || null;
    generateCode();
    var vs = $('volSection'); if (vs) vs.style.display = 'none';

    copyOfName = src.eventName || 'event';
    current = 1;
    render();
    showFeedback('Copy of "' + copyOfName + '". Choose the dates, then save. Registrants, volunteers and reminders are not copied.', 'success');
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  window.CGP_eventWizard = { go: go, next: function () { go(current + 1); }, back: function () { go(current - 1); },
                             sync: sync, toggle: togglePref, startCopy: startCopy, stepProblem: stepProblem,
                             details: function () { showVolunteers(false); }, saveThenVolunteers: saveThenVolunteers,
                             volunteers: function () { return { allowed: volAllowed, open: volOpen }; },
                             allowVolunteers: function (on) { volAllowed = !!on; if (!volAllowed) volOpen = false; render(); },
                             current: function () { return current; }, active: active };

  render();
})();
