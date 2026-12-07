/**
 * member-merge.js — "Find duplicates" on Admin → Families (2026-12-07).
 *
 * Lists pairs of people who look like the same person, lets an administrator choose
 * which record to keep, shows exactly what would move, and merges only after an
 * explicit confirmation. The server decides what is a duplicate, what may be merged
 * and what moves; this file only shows it. All text is written with textContent.
 */
(function () {
  'use strict';
  var overlay = null;

  function el(tag, attrs, text) {
    var e = document.createElement(tag);
    if (attrs) Object.keys(attrs).forEach(function (k) {
      if (k === 'class') e.className = attrs[k]; else if (k === 'style') e.style.cssText = attrs[k]; else e.setAttribute(k, attrs[k]);
    });
    if (text != null) e.textContent = text;
    return e;
  }
  function api(url, opts) {
    return fetch(url, Object.assign({ credentials: 'same-origin' }, opts || {})).then(function (r) {
      return r.json().catch(function () { return {}; }).then(function (d) {
        if (!r.ok) throw new Error(d.error || 'Something went wrong. Please try again.');
        return d;
      });
    });
  }

  var CSS = '.mm-overlay{position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:1200;display:flex;align-items:flex-start;justify-content:center;padding:24px 12px;overflow-y:auto;}'
    + '.mm-box{background:#fff;border-radius:14px;max-width:820px;width:100%;box-shadow:0 12px 40px rgba(0,0,0,.25);}'
    + '.mm-head{display:flex;justify-content:space-between;align-items:center;padding:18px 22px;border-bottom:1px solid #eee;}'
    + '.mm-head h2{font-size:18px;color:#673147;margin:0;}'
    + '.mm-close{font-size:22px;color:#777;min-width:44px;min-height:44px;background:none;border:0;cursor:pointer;}'
    + '.mm-body{padding:16px 22px 22px;font-size:14px;color:#333;}'
    + '.mm-help{font-size:12.5px;color:#777;line-height:1.55;margin:0 0 12px;}'
    + '.mm-pair{border:1px solid #e6e1e4;border-radius:10px;padding:12px;margin-bottom:12px;}'
    + '.mm-two{display:grid;grid-template-columns:1fr 1fr;gap:12px;}@media(max-width:600px){.mm-two{grid-template-columns:1fr;}}'
    + '.mm-person{border:1.5px solid #ddd;border-radius:8px;padding:10px 12px;cursor:pointer;display:block;}'
    + '.mm-person.sel{border-color:#673147;background:#faf5f7;}'
    + '.mm-person strong{font-size:14.5px;}.mm-person div{font-size:12.5px;color:#555;margin-top:2px;overflow-wrap:anywhere;}'
    + '.mm-tag{display:inline-block;background:#f0e8ec;color:#673147;font-size:11.5px;font-weight:600;border-radius:10px;padding:2px 8px;margin-right:6px;}'
    + '.mm-btn{background:#673147;color:#fff;border:0;border-radius:8px;padding:9px 16px;font-weight:600;font-size:13.5px;min-height:44px;cursor:pointer;}'
    + '.mm-btn.sec{background:#fff;color:#673147;border:1.5px solid #673147;}.mm-btn:disabled{opacity:.55;cursor:not-allowed;}'
    + '.mm-prev{background:#fafafc;border:1px solid #e6e6ee;border-radius:8px;padding:10px 12px;margin-top:10px;font-size:13px;line-height:1.7;}'
    + '.mm-err{color:#c62828;font-size:13px;margin-top:8px;}.mm-ok{color:#256b38;font-size:13px;margin-top:8px;}'
    + '.mm-actions{display:flex;flex-wrap:wrap;gap:10px;margin-top:10px;align-items:center;}';

  function personCard(p, name, checked) {
    var lab = el('label', { class: 'mm-person' + (checked ? ' sel' : '') });
    var r = el('input', { type: 'radio', name: name, value: String(p.id), style: 'margin-right:8px;' });
    r.checked = checked;
    var head = el('strong'); head.appendChild(r); head.appendChild(document.createTextNode('Keep ' + (p.name || 'this person')));
    lab.appendChild(head);
    [[p.role, p.memberType].filter(Boolean).join(' · '), p.email, p.phone, p.birthday ? 'Birthday ' + p.birthday : '',
     p.city, p.added ? 'Added ' + p.added : '', p.hasPortalLogin ? 'Has a Member Portal login' : ''].forEach(function (t) {
      if (t) lab.appendChild(el('div', null, t));
    });
    return lab;
  }

  function renderPair(pair, idx, host) {
    var box = el('div', { class: 'mm-pair' });
    var tags = el('div', { style: 'margin-bottom:8px;' });
    tags.appendChild(el('span', { style: 'font-size:12.5px;color:#777;margin-right:6px;' }, 'Same name and same'));
    (pair.matchedOn || []).forEach(function (m) { tags.appendChild(el('span', { class: 'mm-tag' }, m)); });
    box.appendChild(tags);

    // Default: keep the one with a portal login, otherwise the older record.
    var keepA = pair.a.hasPortalLogin || (!pair.b.hasPortalLogin && String(pair.a.added || '') <= String(pair.b.added || ''));
    var two = el('div', { class: 'mm-two' });
    var name = 'mmKeep' + idx;
    var ca = personCard(pair.a, name, keepA), cb = personCard(pair.b, name, !keepA);
    two.appendChild(ca); two.appendChild(cb);
    box.appendChild(two);

    var actions = el('div', { class: 'mm-actions' });
    var bPrev = el('button', { type: 'button', class: 'mm-btn sec' }, 'See what will move');
    var bMerge = el('button', { type: 'button', class: 'mm-btn' }, 'Merge these two');
    bMerge.disabled = true;
    actions.appendChild(bPrev); actions.appendChild(bMerge);
    box.appendChild(actions);
    var prev = el('div', { class: 'mm-prev', style: 'display:none;', 'aria-live': 'polite' });
    var note = el('div', { role: 'status' });
    box.appendChild(prev); box.appendChild(note);

    function ids() {
      var keep = box.querySelector('input[name="' + name + '"]:checked').value;
      var remove = String(keep) === String(pair.a.id) ? pair.b.id : pair.a.id;
      return { keepId: Number(keep), removeId: Number(remove) };
    }
    function reset() { bMerge.disabled = true; prev.style.display = 'none'; note.textContent = ''; note.className = ''; }
    [ca, cb].forEach(function (c) {
      c.querySelector('input').addEventListener('change', function () {
        ca.classList.toggle('sel', ca.querySelector('input').checked);
        cb.classList.toggle('sel', cb.querySelector('input').checked);
        reset();
      });
    });

    bPrev.addEventListener('click', function () {
      reset();
      var q = ids();
      api('/api/families/merge/preview?keepId=' + q.keepId + '&removeId=' + q.removeId).then(function (d) {
        prev.textContent = '';
        prev.appendChild(el('div', null, 'Keeping ' + d.keep.name + ' (added ' + (d.keep.added || 'earlier') + '). The other record will be removed from the lists; it is not erased.'));
        if (!d.moves.length) prev.appendChild(el('div', null, 'The record being removed has no history to move.'));
        d.moves.forEach(function (m) {
          prev.appendChild(el('div', null, '• ' + m.label + ': ' + m.moves + ' will move'
            + (m.stays ? ', ' + m.stays + ' stay because the kept person already has the same' : '')));
        });
        if (d.fills && d.fills.length) prev.appendChild(el('div', null, 'Blank details that will be filled in: ' + d.fills.join(', ') + '.'));
        if (d.familyRemoved) prev.appendChild(el('div', null, 'The removed person is the only one in their family, so that family is removed too.'));
        prev.style.display = '';
        bMerge.disabled = false;
      }).catch(function (e) { note.className = 'mm-err'; note.textContent = e.message; });
    });

    bMerge.addEventListener('click', function () {
      var q = ids();
      if (!window.confirm('Merge these two records? The one not kept is removed from the lists.')) return;
      bMerge.disabled = true; bPrev.disabled = true;
      api('/api/families/merge', { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ keepId: q.keepId, removeId: q.removeId, confirmed: true }) }).then(function () {
        box.textContent = '';
        box.appendChild(el('div', { class: 'mm-ok' }, 'Merged. Refresh the Families page to see the change.'));
      }).catch(function (e) { note.className = 'mm-err'; note.textContent = e.message; bPrev.disabled = false; });
    });
    host.appendChild(box);
  }

  function close() { if (overlay) { overlay.remove(); overlay = null; } }

  function open() {
    if (overlay) return;
    if (!document.getElementById('mmStyle')) { var st = el('style', { id: 'mmStyle' }); st.textContent = CSS; document.head.appendChild(st); }
    overlay = el('div', { class: 'mm-overlay', role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': 'mmTitle' });
    var box = el('div', { class: 'mm-box' });
    var head = el('div', { class: 'mm-head' });
    head.appendChild(el('h2', { id: 'mmTitle' }, 'Possible duplicate people'));
    var x = el('button', { type: 'button', class: 'mm-close', 'aria-label': 'Close', title: 'Close' }, '×');
    x.addEventListener('click', close);
    head.appendChild(x);
    var body = el('div', { class: 'mm-body' }, 'Looking…');
    box.appendChild(head); box.appendChild(body); overlay.appendChild(box);
    overlay.addEventListener('click', function (e) { if (e.target === overlay) close(); });
    document.body.appendChild(overlay);
    x.focus();

    api('/api/families/duplicates').then(function (d) {
      body.textContent = '';
      body.appendChild(el('p', { class: 'mm-help' },
        'People are listed here when they have the same first and last name and also share an email, phone number or birthday. '
        + 'Choose the record to keep, check what will move, then merge. Giving, groups, attendance, pledges and volunteering move to the kept record.'));
      if (!d.pairs.length) body.appendChild(el('p', null, 'No possible duplicates were found.'));
      d.pairs.forEach(function (p, i) { renderPair(p, i, body); });
      if (d.recentMerges && d.recentMerges.length) {
        body.appendChild(el('p', { class: 'mm-help', style: 'margin-top:14px;' }, 'Recent merges: '
          + d.recentMerges.slice(0, 5).map(function (m) { return m.removed + ' into ' + m.kept + ' (' + String(m.at || '').slice(0, 10) + ')'; }).join('; ') + '.'));
      }
    }).catch(function (e) { body.textContent = e.message; });
  }

  window.CGP_openMemberMerge = open;
})();
