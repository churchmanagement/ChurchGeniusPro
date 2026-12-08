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
    document.querySelectorAll('[data-wiz-step]').forEach(function (sec) {
      var n = parseInt(sec.getAttribute('data-wiz-step'), 10);
      sec.classList.toggle('wiz-hidden', on && n !== current);
    });
    if (bar) {
      bar.hidden = !on;
      if (on) {
        bar.innerHTML = STEPS.map(function (s) {
          var cls = 'wiz-step' + (s.n === current ? ' is-current' : (s.n < current ? ' is-done' : ''));
          return '<button type="button" class="' + cls + '" onclick="CGP_eventWizard.go(' + s.n + ')"' +
            (s.n === current ? ' aria-current="step"' : '') + '>' +
            '<span class="wiz-num">' + (s.n < current ? '✓' : s.n) + '</span>' +
            '<span class="wiz-lbl">' + s.label + '</span></button>';
        }).join('');
      }
    }
    var last = current === STEPS.length;
    if (review) {
      review.hidden = !(on && last);
      if (on && last) review.innerHTML = summaryHtml();
    }
    if (back) back.hidden = !on || current === 1;
    if (next) next.hidden = !on || last;
    if (save) save.style.display = (on && !last) ? 'none' : '';
    if (toggle) {
      toggle.hidden = isEditing();
      toggle.textContent = prefOff() ? 'Use step-by-step' : 'Show all on one page';
    }
    var title = $('formTitle');
    if (title) title.textContent = isEditing() ? 'Edit Event' : (copyOfName ? 'Duplicate Event' : 'Add Event');
  }

  /** Called by event.html whenever the form changes between new / edit. */
  function sync(opts) {
    if (opts && opts.reset) { current = 1; copyOfName = null; }
    if (isEditing()) copyOfName = null;
    render();
  }

  function togglePref() {
    setPref(!prefOff());
    current = 1;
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
                             current: function () { return current; }, active: active };

  render();
})();
