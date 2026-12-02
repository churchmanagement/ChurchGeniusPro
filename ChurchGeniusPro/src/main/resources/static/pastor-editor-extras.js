/*
 * Pastor's Corner — editor extras (Phases C, D, G; 2026-12-02).
 * ✨ AI tab: actions, Prepare My Sunday Sermon, conversation, dictation and Voice-to-Sermon.
 * 📅 Plan tab: link to a church event / meeting occurrence, preparation deadline, books used.
 * Every AI result is shown as a draft; nothing goes into the sermon until the pastor presses Insert.
 * Verse text is only ever taken from the public-domain Bible (KJV/WEB/ASV) on the server.
 */
(function () {
  'use strict';
  var P = null, $ = function (id) { return document.getElementById(id); };
  var X = { actions: null, aiEnabled: false, label: '', chat: [], rendered: false, rec: null };

  function E() { return P.esc.apply(null, arguments); }
  function M(e, fb) { return P.msg(e, fb); }
  function api(u, m, b) { return P.api(u, m, b); }

  document.addEventListener('cgp:pastor-rendered', function () {
    P = window.CGP_pastorSermon; if (!P) return;
    var S = P.state, acc = (S.meta && S.meta.access) || {}, church = !!(S.meta && S.meta.church);
    var aiOk = church || acc['pastor.ai'] === true;
    $('tab-ai').hidden = !aiOk || !S.mine;
    $('tab-plan').hidden = !S.mine;
    if ($('exportBtn')) $('exportBtn').onclick = function () { if (window.CGP_pastorExport) window.CGP_pastorExport.open(S.id, S.dirty ? P.save : null); };
    if (!X.rendered) { X.rendered = true; if (aiOk && S.mine) buildAi(); if (S.mine) buildPlan(); }
    else if (S.mine) refreshPlan();
  });
  document.addEventListener('cgp:pastor-tab', function (e) {
    if (e.detail === 'plan') refreshPlan();
    if (e.detail === 'ai' && !X.actions) loadActions();
  });

  /* ═══ AI ═══════════════════════════════════════════════════════════════ */
  function buildAi() {
    $('pane-ai').innerHTML =
      '<div class="banner info" id="aiOff" hidden><span class="sp">The AI assistant is not available right now. Your sermon is unaffected.</span></div>' +
      '<label class="f" for="aiAction">What would you like help with?</label>' +
      '<select class="in" id="aiAction" style="margin-bottom:6px;"><option>Loading…</option></select>' +
      '<label class="f" for="aiInput">Topic, passage or request</label>' +
      '<textarea class="in" id="aiInput" rows="2" maxlength="2000" style="margin-bottom:6px;" placeholder="e.g. Luke 15:11-32, or “grace for the weary”"></textarea>' +
      '<label class="f" for="aiExtra">Notes for the assistant (optional)</label>' +
      '<input class="in" id="aiExtra" maxlength="300" style="margin-bottom:6px;" placeholder="e.g. for a youth audience, 25 minutes" />' +
      '<p class="muted" style="margin:0 0 6px;">Selected text in the editor is used for Expand, Shorten and Rewrite.</p>' +
      '<div style="display:flex; gap:6px; flex-wrap:wrap; margin-bottom:8px;">' +
      '<button class="pc-btn small primary" type="button" id="aiGo">✨ Ask</button>' +
      '<button class="pc-btn small" type="button" id="aiPrep">🗓 Prepare My Sunday Sermon</button>' +
      '<button class="pc-btn small" type="button" id="aiDictate" aria-pressed="false">🎙 Dictate</button>' +
      '<button class="pc-btn small" type="button" id="aiVoice" aria-pressed="false">🗣 Voice to sermon</button></div>' +
      '<div class="banner err" id="aiErr" role="alert" hidden></div>' +
      '<div id="aiOut" aria-live="polite"></div>' +
      '<hr style="border:none; border-top:1px solid #eef0f6; margin:12px 0;">' +
      '<label class="f" for="chatIn">Talk it through</label>' +
      '<div id="chatLog" style="max-height:240px; overflow:auto; font-size:12.5px; margin-bottom:6px;"></div>' +
      '<div style="display:flex; gap:6px;"><input class="in" id="chatIn" maxlength="2000" placeholder="Ask anything about this sermon…" /><button class="pc-btn small" type="button" id="chatGo">Send</button></div>' +
      '<p class="bible" id="aiLabel"></p>';
    $('aiGo').addEventListener('click', runAction);
    $('aiPrep').addEventListener('click', prepareDialog);
    $('aiDictate').addEventListener('click', function () { toggleRecord('dictate', this); });
    $('aiVoice').addEventListener('click', function () { toggleRecord('voice', this); });
    $('chatGo').addEventListener('click', sendChat);
    $('chatIn').addEventListener('keydown', function (e) { if (e.key === 'Enter') sendChat(); });
  }

  function loadActions() {
    api('/api/pastor/ai-actions').then(function (r) {
      X.actions = r.actions || []; X.aiEnabled = !!r.enabled; X.label = r.label || '';
      var sel = $('aiAction'); sel.innerHTML = '';
      var g1 = document.createElement('optgroup'); g1.label = 'For this sermon';
      var g2 = document.createElement('optgroup'); g2.label = 'Other resources';
      X.actions.forEach(function (a) { var o = document.createElement('option'); o.value = a.key; o.textContent = a.label; (a.resource ? g2 : g1).appendChild(o); });
      sel.appendChild(g1); sel.appendChild(g2);
      $('aiOff').hidden = X.aiEnabled;
      ['aiGo','aiPrep','aiDictate','aiVoice','chatGo'].forEach(function (b) { $(b).disabled = !X.aiEnabled; });
      $('aiLabel').textContent = X.label;
      if (!$('aiInput').value) $('aiInput').value = $('mainRef').value || '';
    }, function (e) { showErr(M(e, 'The AI assistant could not be loaded.')); });
  }

  function showErr(t) { var el = $('aiErr'); if (!el) return; el.textContent = t || ''; el.hidden = !t; }
  function busy(btn, on, label) { btn.disabled = on; if (on) { btn.dataset.t = btn.textContent; btn.textContent = label || 'Working…'; } else if (btn.dataset.t) btn.textContent = btn.dataset.t; }

  function runAction() {
    var S = P.state, btn = $('aiGo'); showErr('');
    var body = { action: $('aiAction').value, sermonId: S.id, input: $('aiInput').value, selection: P.selectedText(), extra: $('aiExtra').value };
    busy(btn, true, 'Thinking…');
    var go = function () {
      api('/api/pastor/ai/run', 'POST', body).then(function (r) { busy(btn, false); showDraft($('aiOut'), r); },
        function (e) { busy(btn, false); showErr(M(e, 'The assistant could not answer.')); });
    };
    if (S.dirty) P.save(true, false).then(go, go); else go();
  }

  /** A draft card: preview, verified references, and Insert / Add as section / Copy / Discard. */
  function showDraft(host, r, opts) {
    opts = opts || {};
    var S = P.state;
    var refs = r.references || [];
    var div = document.createElement('div'); div.className = 'res';
    div.innerHTML = '<div class="muted" style="font-weight:700; color:#673147;">' + E(r.actionLabel || 'AI draft') + ' — draft, not saved</div>' +
      '<div class="rx ai-draft" style="font-family:Georgia,serif; font-size:13.5px; border-left:3px solid #e3d3da; padding-left:8px;">' + (r.html || '') + '</div>' +
      (refs.length ? '<div class="muted"><b>References (checked against the Bible):</b></div><div class="ai-refs"></div>' : '') +
      ((r.removedReferences || []).length ? '<div class="banner warn" style="margin:6px 0;">' + E(r.removedReferences.length + ' suggested reference(s) do not exist in the Bible and were removed: ' + r.removedReferences.join(', ')) + '</div>' : '') +
      (r.unverifiedInline ? '<div class="banner warn" style="margin:6px 0;">' + E(r.unverifiedInline + ' reference(s) in the text could not be found in the Bible and are marked “reference not verified”. Check them before using.') + '</div>' : '') +
      '<div class="muted" style="font-size:11px;">' + E(r.label || X.label) + '</div><div class="ra" style="margin-top:6px;"></div>';
    var rbox = div.querySelector('.ai-refs');
    refs.forEach(function (x) {
      var d = document.createElement('div'); d.style.margin = '4px 0'; d.style.fontSize = '12.5px';
      d.innerHTML = '<b>' + E(x.ref) + '</b>' + (x.why ? ' — ' + E(x.why) : '') + (x.text ? '<div style="color:#444; font-family:Georgia,serif;">' + E(x.text) + ' <span class="muted">(' + E(x.translation) + ')</span></div>' : '') +
        (x.verified === false ? '<div class="muted">Could not be checked right now.</div>' : '');
      if (!S.readOnly && !S.archived) {
        var add = document.createElement('button'); add.type = 'button'; add.className = 'pc-btn small'; add.textContent = '＋ Add to references';
        add.addEventListener('click', function () {
          var p = P.parseLabel(x.ref);
          if (!p) return;
          if (S.refs.some(function (z) { return P.refLabel(z) === P.refLabel(p); })) { P.setState('That reference is already here'); return; }
          if (S.refs.length >= 100) return;
          S.refs.push(p); P.renderRefs(); P.changed(); P.setState(x.ref + ' added to references');
        });
        d.appendChild(add);
      }
      rbox.appendChild(d);
    });
    var ra = div.querySelector('.ra');
    function b(label, fn, primary) { var e = document.createElement('button'); e.type = 'button'; e.className = 'pc-btn small' + (primary ? ' primary' : ''); e.textContent = label; e.addEventListener('click', fn); ra.appendChild(e); return e; }
    if (!S.readOnly && !S.archived && !opts.noInsert) {
      b('Insert at cursor', function () { if (P.insertHtml(r.html || '')) { P.setState('AI draft inserted — review it before saving'); } }, true);
      var kindSel = document.createElement('select'); kindSel.className = 'in'; kindSel.style.width = 'auto'; kindSel.setAttribute('aria-label', 'Section type for the new section');
      Object.keys(P.KIND_LABEL).forEach(function (k) { if (k === 'NOTES') return; var o = document.createElement('option'); o.value = k; o.textContent = P.KIND_LABEL[k]; kindSel.appendChild(o); });
      kindSel.value = guessKind(r.action);
      ra.appendChild(kindSel);
      b('Add as new section', function () {
        var sec = P.addSection(kindSel.value, r.actionLabel || '', r.html || '', null, false);
        if (sec) { P.renderOutline(); P.setState('Added as a new section — review it before saving'); sec.el.scrollIntoView({ behavior: 'smooth', block: 'start' }); }
      });
    }
    b('Copy', function () { try { navigator.clipboard.writeText(r.text || ''); P.setState('Copied'); } catch (e) { P.setState('Copy is not available here', true); } });
    b('Discard', function () { div.remove(); });
    if (opts.append) host.appendChild(div); else { host.innerHTML = ''; host.appendChild(div); }
    return div;
  }

  function guessKind(a) {
    return { introduction: 'INTRODUCTION', conclusion: 'CONCLUSION', illustration: 'ILLUSTRATION', application: 'APPLICATION', explain: 'EXPLANATION',
             discussion: 'DISCUSSION', prayer: 'PRAYER', points: 'POINT', outline: 'POINT' }[a] || 'POINT';
  }

  /* ── Prepare My Sunday Sermon ── */
  function prepareDialog() {
    P = P || window.CGP_pastorSermon;
    P.openModal('🗓 Prepare My Sunday Sermon',
      '<p class="muted" style="margin-top:0;">The assistant drafts a complete sermon for you to review. It is created as a <b>new draft sermon</b> only if you choose — this sermon is not changed.</p>' +
      '<label class="f" for="prPassage">Passage or topic</label><input class="in" id="prPassage" maxlength="300" style="margin-bottom:8px;" />' +
      '<div style="display:flex; gap:8px; flex-wrap:wrap; margin-bottom:8px;"><div style="flex:1; min-width:120px;"><label class="f" for="prMin">Length (minutes)</label><input class="in" id="prMin" type="number" min="5" max="90" value="30" /></div>' +
      '<div style="flex:2; min-width:180px;"><label class="f" for="prAud">Audience (optional)</label><input class="in" id="prAud" maxlength="200" placeholder="e.g. families, new believers" /></div></div>' +
      '<label class="f" for="prNotes">Your notes (optional)</label><textarea class="in" id="prNotes" rows="3" maxlength="2000"></textarea>' +
      '<div class="banner err" id="prErr" hidden style="margin-top:8px;"></div>' +
      '<div style="margin-top:10px;"><button class="pc-btn primary" type="button" id="prGo">Draft it</button></div><div id="prOut" style="margin-top:12px;"></div>');
    $('prPassage').value = ($('mainRef') && $('mainRef').value) || ($('aiInput') && $('aiInput').value) || ($('nRef') && $('nRef').value) || '';
    $('prGo').addEventListener('click', function () {
      var btn = this; $('prErr').hidden = true; busy(btn, true, 'Drafting… (this can take a minute)');
      api('/api/pastor/ai/prepare', 'POST', { passage: $('prPassage').value, minutes: $('prMin').value, audience: $('prAud').value, notes: $('prNotes').value }).then(function (r) {
        busy(btn, false); showProposal(r);
      }, function (e) { busy(btn, false); $('prErr').textContent = M(e, 'The draft could not be prepared.'); $('prErr').hidden = false; });
    });
  }

  function showProposal(r) {
    var out = $('prOut');
    var h = '<div class="res"><div style="font-weight:800; font-size:15px;">' + E(r.title || 'Sermon draft') + '</div>' +
      '<div class="muted">' + E([r.subject, r.mainRef].filter(Boolean).join(' · ')) + '</div>' +
      (r.html ? '<div class="rx">' + r.html + '</div>' : '');
    (r.sections || []).forEach(function (s) { h += '<h4 style="margin:10px 0 2px; font-size:13px; color:#673147;">' + E(s.title || P.KIND_LABEL[s.kind] || s.kind) + '</h4><div class="rx" style="font-family:Georgia,serif;">' + (s.html || '') + '</div>'; });
    if ((r.references || []).length) h += '<div class="muted"><b>References (checked):</b> ' + E(r.references.map(function (x) { return x.ref; }).join(', ')) + '</div>';
    if ((r.removedReferences || []).length) h += '<div class="banner warn">' + E('Removed because they do not exist in the Bible: ' + r.removedReferences.join(', ')) + '</div>';
    if (r.unverifiedInline) h += '<div class="banner warn">' + E(r.unverifiedInline + ' reference(s) in the text are marked “reference not verified”.') + '</div>';
    h += '<div class="muted" style="font-size:11px;">' + E(r.label || '') + '</div>' +
      '<div style="margin-top:10px; display:flex; gap:8px; flex-wrap:wrap;"><button class="pc-btn primary" type="button" id="prCreate">Create a new draft sermon from this</button></div></div>';
    out.innerHTML = h;
    $('prCreate').addEventListener('click', function () {
      var btn = this; btn.disabled = true;
      createFromProposal(r).then(function (id) { location.href = '/pastorsCorner/sermon?id=' + encodeURIComponent(id); },
        function (e) { btn.disabled = false; $('prErr').textContent = M(e, 'The sermon could not be created.'); $('prErr').hidden = false; });
    });
  }

  /** Creates a NEW blank sermon, then saves the proposal into it (the current sermon is never touched). */
  function createFromProposal(r) {
    return api('/api/pastor/sermons', 'POST', { title: r.title || 'Sermon draft', subject: r.subject || '', mainRef: r.mainRef || '', template: 'blank' }).then(function (c) {
      return api('/api/pastor/sermons/' + c.id).then(function (d) {
        var s = d.sermon || {};
        var refs = (r.references || []).map(function (x) { return P.parseLabel(x.ref); }).filter(Boolean).slice(0, 100);
        var main = r.mainRef ? P.parseLabel(r.mainRef) : null;
        if (main) { main.role = 'MAIN'; refs = [main].concat(refs.filter(function (z) { return P.refLabel(z) !== P.refLabel(main); })); }
        return api('/api/pastor/sermons/' + c.id, 'PUT', {
          rowVersion: s.rowVersion, title: s.title, subject: s.subject || '', mainRef: s.mainRef || '', status: 'DRAFT', visibility: 'PRIVATE',
          sections: (r.sections || []).map(function (x) { return { kind: x.kind, title: x.title, html: x.html }; })
            .concat([{ kind: 'NOTES', title: 'Private notes', html: '<p>Drafted with the AI assistant — review every section and reference before preaching.</p>' }]),
          refs: refs, tags: []
        }).then(function () { return c.id; });
      });
    });
  }

  /* ── conversation ── */
  function sendChat() {
    var t = $('chatIn').value.trim(); if (!t) return;
    X.chat.push({ role: 'user', content: t }); $('chatIn').value = ''; renderChat();
    var btn = $('chatGo'); busy(btn, true, '…');
    api('/api/pastor/ai/chat', 'POST', { messages: X.chat.slice(-20), sermonId: P.state.id }).then(function (r) {
      busy(btn, false); X.chat.push({ role: 'assistant', content: r.text || '', draft: r }); renderChat();
    }, function (e) { busy(btn, false); X.chat.pop(); renderChat(); showErr(M(e, 'The assistant could not answer.')); });
  }
  function renderChat() {
    var log = $('chatLog'); log.innerHTML = '';
    X.chat.forEach(function (m) {
      if (m.role === 'user') { var d = document.createElement('div'); d.style.cssText = 'text-align:right; margin:4px 0;'; d.innerHTML = '<span style="background:#f6edf1; border-radius:10px; padding:4px 8px; display:inline-block;">' + E(m.content) + '</span>'; log.appendChild(d); }
      else showDraft(log, Object.assign({ actionLabel: 'Assistant' }, m.draft), { append: true });
    });
    log.scrollTop = log.scrollHeight;
  }

  /* ── dictation / Voice-to-Sermon ── */
  function toggleRecord(mode, btn) {
    if (X.rec) { X.rec.stop(); return; }
    if (!navigator.mediaDevices || !window.MediaRecorder) { showErr('Recording is not supported in this browser.'); return; }
    showErr('');
    navigator.mediaDevices.getUserMedia({ audio: true }).then(function (stream) {
      var chunks = [], rec = new MediaRecorder(stream);
      X.rec = rec; btn.setAttribute('aria-pressed', 'true'); btn.dataset.t = btn.textContent; btn.textContent = '⏹ Stop';
      rec.ondataavailable = function (e) { if (e.data && e.data.size) chunks.push(e.data); };
      rec.onstop = function () {
        stream.getTracks().forEach(function (t) { t.stop(); });
        X.rec = null; btn.setAttribute('aria-pressed', 'false'); btn.textContent = btn.dataset.t;
        var blob = new Blob(chunks, { type: rec.mimeType || 'audio/webm' });
        transcribe(blob, mode);
      };
      rec.start();
      setTimeout(function () { if (X.rec === rec) rec.stop(); }, 10 * 60 * 1000);
    }, function () { showErr('The microphone could not be used. Allow microphone access and try again.'); });
  }

  function transcribe(blob, mode) {
    var fd = new FormData(); fd.append('audio', blob, 'dictation.webm');
    var out = $('aiOut'); out.innerHTML = '<p class="muted">Turning your recording into text…</p>';
    window.CGP_api('/api/pastor/ai/voice/transcribe', { method: 'POST', body: fd }).then(function (r) {
      var text = r.text || '';
      if (!text.trim()) { out.innerHTML = '<p class="muted">Nothing was heard. Try again a little closer to the microphone.</p>'; return; }
      if (mode === 'dictate') {
        var div = document.createElement('div'); div.className = 'res';
        div.innerHTML = '<div class="muted" style="font-weight:700; color:#673147;">Your dictation — review before inserting</div><textarea class="in" rows="6" style="margin:6px 0;"></textarea><div class="ra"></div>';
        div.querySelector('textarea').value = text;
        var ra = div.querySelector('.ra');
        var ins = document.createElement('button'); ins.type = 'button'; ins.className = 'pc-btn small primary'; ins.textContent = 'Insert at cursor';
        ins.addEventListener('click', function () { if (P.insertText(div.querySelector('textarea').value + '\n')) P.setState('Dictation inserted'); });
        var dis = document.createElement('button'); dis.type = 'button'; dis.className = 'pc-btn small'; dis.textContent = 'Discard';
        dis.addEventListener('click', function () { div.remove(); });
        ra.appendChild(ins); ra.appendChild(dis);
        out.innerHTML = ''; out.appendChild(div);
      } else {
        out.innerHTML = '<p class="muted">Organising your thoughts into an outline…</p>';
        api('/api/pastor/ai/voice/organize', 'POST', { transcript: text, sermonId: P.state.id }).then(function (r2) {
          showDraft(out, Object.assign({ actionLabel: 'Voice to sermon' }, r2));
        }, function (e) { out.innerHTML = ''; showErr(M(e, 'Your recording could not be organised.')); });
      }
    }, function (e) { out.innerHTML = ''; showErr(M(e, 'The recording could not be turned into text.')); });
  }

  window.CGP_pastorPrepare = prepareDialog;

  /* ═══ Plan ═════════════════════════════════════════════════════════════ */
  function buildPlan() {
    $('pane-plan').innerHTML =
      '<label class="f">Preach this sermon at</label>' +
      '<select class="in" id="plTarget" style="margin-bottom:6px;"><option value="">— Not linked to an event or meeting —</option></select>' +
      '<div class="muted" id="plTargetNote" style="margin-bottom:6px;"></div>' +
      '<div class="grid2" style="margin-bottom:6px;"><div><label class="f" for="plDate">Preaching date</label><input class="in" type="date" id="plDate" /></div>' +
      '<div><label class="f" for="plDeadline">Prepare by</label><input class="in" type="date" id="plDeadline" /></div></div>' +
      '<p class="muted" style="margin:0 0 6px;">While the sermon is a Draft you get a reminder 3 days, 1 day and on the day of the “Prepare by” date.</p>' +
      '<div class="banner err" id="plErr" hidden></div>' +
      '<button class="pc-btn small primary" type="button" id="plSave">Save schedule</button> <a class="pc-btn small" href="/pastorsCorner/calendar" style="text-decoration:none;">📅 Preaching calendar</a>' +
      '<hr style="border:none; border-top:1px solid #eef0f6; margin:12px 0;">' +
      '<label class="f">Books used in this sermon</label><div id="plBooks"></div>' +
      '<div style="display:flex; gap:6px; flex-wrap:wrap; margin-top:6px;"><select class="in" id="plBook" style="flex:2; min-width:140px;"></select>' +
      '<input class="in" id="plPages" maxlength="200" placeholder="Pages" style="flex:1; min-width:70px;" /><button class="pc-btn small" type="button" id="plLink">＋ Link</button></div>' +
      '<p class="muted" style="margin:6px 0 0;"><a href="/pastorsCorner/books">Manage your book library</a></p>';
    $('plSave').addEventListener('click', saveSchedule);
    $('plLink').addEventListener('click', linkBook);
  }

  function refreshPlan() {
    if (!$('plDate')) return;
    var S = P.state, s = {};
    $('plDate').value = $('preachDate').value || '';
    $('plDeadline').value = $('prepDeadline').value || '';
    api('/api/pastor/sermons/' + S.id).then(function (d) { s = d.sermon || {}; loadTargets(s); }, function () { loadTargets({}); });
    loadBooks();
  }

  function loadTargets(s) {
    var base = $('plDate').value ? new Date($('plDate').value + 'T00:00:00') : new Date();
    var from = new Date(base); from.setDate(from.getDate() - 30);
    var to = new Date(base); to.setDate(to.getDate() + 120);
    function iso(d) { return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0'); }
    api('/api/pastor/schedule-targets?from=' + iso(from) + '&to=' + iso(to)).then(function (r) {
      var sel = $('plTarget'); sel.innerHTML = '<option value="">— Not linked to an event or meeting —</option>';
      (r.targets || []).forEach(function (t) {
        var o = document.createElement('option');
        o.value = t.kind + ':' + t.id + ':' + t.date;
        o.textContent = t.date + ' · ' + (t.kind === 'EVENT' ? 'Event' : 'Meeting') + ' · ' + t.name + (t.time ? ' · ' + t.time : '');
        sel.appendChild(o);
      });
      var cur = s.eventId ? 'EVENT:' + s.eventId + ':' + (s.preachDate || '') : s.meetingId ? 'MEETING:' + s.meetingId + ':' + (s.occurrenceDate || '') : '';
      sel.value = cur; if (sel.value !== cur) sel.value = '';
      $('plTargetNote').textContent = (r.targets || []).length ? '' : 'No events or meetings you can see in the coming months.';
    }, function (e) { $('plTargetNote').textContent = M(e, 'Events and meetings could not be loaded.'); });
  }

  function saveSchedule() {
    var S = P.state, btn = $('plSave'), v = $('plTarget').value, body = { preachDate: $('plDate').value, prepDeadline: $('plDeadline').value };
    if (v) { var p = v.split(':'); if (p[0] === 'EVENT') body.eventId = p[1]; else { body.meetingId = p[1]; body.occurrenceDate = p[2]; } }
    $('plErr').hidden = true; busy(btn, true, 'Saving…');
    var go = function () {
      api('/api/pastor/sermons/' + S.id + '/schedule', 'PUT', body).then(function (r) {
        busy(btn, false);
        if (r.rowVersion != null) S.rowVersion = r.rowVersion;
        $('preachDate').value = r.preachDate || ''; $('prepDeadline').value = r.prepDeadline || '';
        $('plDate').value = r.preachDate || '';
        P.setState('Schedule saved');
      }, function (e) { busy(btn, false); $('plErr').textContent = M(e, 'The schedule could not be saved.'); $('plErr').hidden = false; });
    };
    if (S.dirty) P.save(false, false).then(go, go); else go();
  }

  function loadBooks() {
    var S = P.state;
    api('/api/pastor/sermons/' + S.id + '/books').then(function (r) {
      var el = $('plBooks'); el.innerHTML = '';
      if (!(r.books || []).length) el.innerHTML = '<p class="muted" style="margin:0;">None linked.</p>';
      (r.books || []).forEach(function (b) {
        var row = document.createElement('div'); row.className = 'ref-row';
        row.innerHTML = '<span class="lbl">' + E(b.title) + (b.author ? ' — ' + E(b.author) : '') + (b.pages ? ' <span class="muted">(p. ' + E(b.pages) + ')</span>' : '') + '</span>';
        var x = document.createElement('button'); x.type = 'button'; x.className = 'icon-btn'; x.textContent = '✕'; x.setAttribute('aria-label', 'Unlink ' + b.title);
        x.addEventListener('click', function () { api('/api/pastor/sermons/' + S.id + '/books', 'POST', { bookId: b.id, linked: false }).then(loadBooks); });
        row.appendChild(x); el.appendChild(row);
      });
    }, function () { $('plBooks').innerHTML = ''; });
    api('/api/pastor/books').then(function (r) {
      var sel = $('plBook'); sel.innerHTML = '<option value="">Choose a book…</option>';
      (r.books || []).forEach(function (b) { var o = document.createElement('option'); o.value = b.id; o.textContent = b.title + (b.author ? ' — ' + b.author : ''); sel.appendChild(o); });
    }, function () { });
  }

  function linkBook() {
    var id = $('plBook').value; if (!id) return;
    api('/api/pastor/sermons/' + P.state.id + '/books', 'POST', { bookId: id, pages: $('plPages').value, linked: true }).then(function () {
      $('plPages').value = ''; loadBooks(); P.setState('Book linked');
    }, function (e) { $('plErr').textContent = M(e, 'The book could not be linked.'); $('plErr').hidden = false; });
  }
})();
