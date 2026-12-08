/* Phase 8 — drag-and-drop email designer for Compose Email (notifyEmail.html).
 *
 * The designer only builds a list of blocks. It never builds the email's HTML:
 * the server does (EmailDesignRenderer), for both the preview and the send, so
 * what is previewed is what is sent and nothing typed here can become markup.
 * All on-screen text is set with textContent.
 *
 * Page contract:  CGP_emailDesigner.isActive() / hasBlocks() / designJson() /
 *                 reset() / setMode('simple'|'designer') / preview()
 */
(function () {
  'use strict';

  var MAX_BLOCKS = 40, MAX_IMAGES = 5, MAX_IMAGE_BYTES = 2 * 1024 * 1024, MAX_EDGE = 1200;
  var TYPES = [
    { type: 'heading', icon: 'H',  label: 'Heading' },
    { type: 'text',    icon: '¶',  label: 'Text' },
    { type: 'image',   icon: '🖼', label: 'Image' },
    { type: 'button',  icon: '▭',  label: 'Button' },
    { type: 'divider', icon: '—',  label: 'Divider' },
    { type: 'spacer',  icon: '↕',  label: 'Spacer' }
  ];
  var state = { accent: '#673147', blocks: [] };
  var selected = -1, active = false, drag = null, savedId = null, built = false;
  var root, canvas, panel, nameInput, statusEl, listEl, accentInput;

  /* ── tiny DOM helper: text is always a text node ─────────────────────────── */
  function h(tag, props, kids) {
    var el = document.createElement(tag);
    if (props) Object.keys(props).forEach(function (k) {
      var v = props[k];
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k === 'style') el.style.cssText = v;
      else if (k.slice(0, 2) === 'on') el.addEventListener(k.slice(2), v);
      else if (v === true) el.setAttribute(k, '');
      else if (v !== false && v != null) el.setAttribute(k, v);
    });
    (kids || []).forEach(function (c) { if (c) el.appendChild(typeof c === 'string' ? document.createTextNode(c) : c); });
    return el;
  }
  function status(msg, kind) {
    if (!statusEl) return;
    statusEl.textContent = msg || '';
    statusEl.className = 'ed-status' + (kind ? ' ' + kind : '');
  }
  function errText(e, fallback) {
    return (typeof CGP_errorMessage === 'function') ? CGP_errorMessage(e, fallback) : ((e && e.body && e.body.error) || fallback);
  }

  /* ── blocks ──────────────────────────────────────────────────────────────── */
  function newBlock(type) {
    switch (type) {
      case 'heading': return { type: 'heading', text: 'Your heading', align: 'left', level: 1 };
      case 'text':    return { type: 'text', text: 'Write your message here.', align: 'left' };
      case 'image':   return { type: 'image', src: '', alt: '', align: 'center', width: 100, url: '' };
      case 'button':  return { type: 'button', label: 'Learn more', url: '', align: 'center' };
      case 'divider': return { type: 'divider' };
      default:        return { type: 'spacer', size: 24 };
    }
  }
  var STARTERS = {
    Announcement: function () { return [
      { type: 'heading', text: 'An announcement from our church', align: 'center', level: 1 },
      { type: 'text', text: 'Dear church family,\n\nWrite your announcement here.', align: 'left' },
      { type: 'button', label: 'Read more', url: '', align: 'center' },
      { type: 'divider' },
      { type: 'text', text: 'Blessings,\nThe Church Office', align: 'left' } ]; },
    Newsletter: function () { return [
      { type: 'heading', text: 'This month at our church', align: 'left', level: 1 },
      { type: 'image', src: '', alt: '', align: 'center', width: 100, url: '' },
      { type: 'text', text: 'A short welcome for this issue.', align: 'left' },
      { type: 'divider' },
      { type: 'heading', text: 'Coming up', align: 'left', level: 2 },
      { type: 'text', text: 'List your upcoming services and events.', align: 'left' },
      { type: 'heading', text: 'Prayer and thanks', align: 'left', level: 2 },
      { type: 'text', text: 'Share prayer requests and thanks.', align: 'left' } ]; },
    'Event invitation': function () { return [
      { type: 'heading', text: 'You are invited', align: 'center', level: 1 },
      { type: 'image', src: '', alt: '', align: 'center', width: 100, url: '' },
      { type: 'text', text: 'Event name\nDate and time\nPlace', align: 'center' },
      { type: 'button', label: 'Register', url: '', align: 'center' },
      { type: 'spacer', size: 16 },
      { type: 'text', text: 'We hope to see you there.', align: 'center' } ]; }
  };
  function imageCount() { return state.blocks.filter(function (b) { return b.type === 'image' && b.src; }).length; }

  function insert(block, at) {
    if (state.blocks.length >= MAX_BLOCKS) { status('An email can have at most ' + MAX_BLOCKS + ' blocks.', 'error'); return; }
    var i = (at == null || at < 0 || at > state.blocks.length) ? state.blocks.length : at;
    state.blocks.splice(i, 0, block);
    selected = i;
    status('');
    render();
  }
  function move(from, to) {
    if (from === to || from < 0 || from >= state.blocks.length) return;
    var b = state.blocks.splice(from, 1)[0];
    var i = Math.max(0, Math.min(state.blocks.length, to));
    state.blocks.splice(i, 0, b);
    selected = i;
    render();
  }
  function remove(i) {
    state.blocks.splice(i, 1);
    selected = Math.min(selected, state.blocks.length - 1);
    render();
  }

  /* ── canvas ──────────────────────────────────────────────────────────────── */
  function blockView(b) {
    var a = 'text-align:' + (b.align || 'left') + ';';
    if (b.type === 'heading') return h('div', { class: 'ed-v-heading', style: a + 'color:' + state.accent + ';font-size:' + (b.level === 2 ? 20 : 26) + 'px;', text: b.text || 'Heading' });
    if (b.type === 'text')    return h('div', { class: 'ed-v-text', style: a, text: b.text || 'Text' });
    if (b.type === 'button')  return h('div', { style: a }, [h('span', { class: 'ed-v-button', style: 'background:' + state.accent + ';', text: b.label || 'Button' })]);
    if (b.type === 'divider') return h('div', { class: 'ed-v-divider' });
    if (b.type === 'spacer')  return h('div', { class: 'ed-v-spacer', style: 'height:' + (b.size || 24) + 'px;', text: 'Space' });
    if (b.src) {
      var img = h('img', { alt: b.alt || '', style: 'width:' + (b.width || 100) + '%;' });
      img.src = b.src;
      return h('div', { style: a + 'font-size:0;' }, [img]);
    }
    return h('div', { class: 'ed-v-noimage', text: 'Image — select this block, then choose a picture' });
  }
  function toolBtn(label, title, fn, disabled) {
    return h('button', { type: 'button', class: 'ed-tool', title: title, 'aria-label': title, disabled: !!disabled,
      onclick: function (e) { e.stopPropagation(); fn(); } }, [label]);
  }
  function renderCanvas() {
    canvas.textContent = '';
    if (!state.blocks.length) {
      canvas.appendChild(h('div', { class: 'ed-empty', text: 'Drag a block here, tap a block above to add it, or start from a layout.' }));
      return;
    }
    state.blocks.forEach(function (b, i) {
      var el = h('div', { class: 'ed-block' + (i === selected ? ' is-selected' : ''), draggable: 'true', tabindex: '0', 'data-i': i,
        role: 'button', 'aria-label': b.type + ' block ' + (i + 1) + ' of ' + state.blocks.length,
        onclick: function () { selected = i; render(); },
        onkeydown: function (e) { if (e.target === el && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); selected = i; render(); } },
        ondragstart: function (e) { drag = { kind: 'move', index: i }; e.dataTransfer.effectAllowed = 'move'; try { e.dataTransfer.setData('text/plain', 'block'); } catch (x) {} el.classList.add('is-dragging'); },
        ondragend: function () { drag = null; clearMarker(); el.classList.remove('is-dragging'); }
      }, [
        h('div', { class: 'ed-tools' }, [
          toolBtn('↑', 'Move up', function () { move(i, i - 1); }, i === 0),
          toolBtn('↓', 'Move down', function () { move(i, i + 1); }, i === state.blocks.length - 1),
          toolBtn('⧉', 'Duplicate', function () {
            if (b.type === 'image' && b.src && imageCount() >= MAX_IMAGES) { status('An email can have at most ' + MAX_IMAGES + ' images.', 'error'); return; }
            insert(JSON.parse(JSON.stringify(b)), i + 1); }),
          toolBtn('✕', 'Remove', function () { remove(i); })
        ]),
        blockView(b)
      ]);
      canvas.appendChild(el);
    });
  }
  var marker = null, markerAt = -1;
  function clearMarker() { if (marker && marker.parentNode) marker.parentNode.removeChild(marker); marker = null; markerAt = -1; }
  function dropIndex(clientY) {
    var els = canvas.querySelectorAll('.ed-block');
    for (var i = 0; i < els.length; i++) {
      var r = els[i].getBoundingClientRect();
      if (clientY < r.top + r.height / 2) return i;
    }
    return els.length;
  }
  function onDragOver(e) {
    if (!drag) return;
    e.preventDefault();
    var i = dropIndex(e.clientY);
    if (marker && markerAt === i) return;          // already showing this position
    clearMarker();
    marker = h('div', { class: 'ed-marker' });
    markerAt = i;
    var els = canvas.querySelectorAll('.ed-block');
    if (i >= els.length) canvas.appendChild(marker); else canvas.insertBefore(marker, els[i]);
  }
  function onDrop(e) {
    if (!drag) return;
    e.preventDefault();
    var i = dropIndex(e.clientY), d = drag;
    drag = null; clearMarker();
    if (d.kind === 'new') insert(newBlock(d.type), i);
    else move(d.index, i > d.index ? i - 1 : i);
  }

  /* ── settings panel ──────────────────────────────────────────────────────── */
  function field(label, control) { return h('label', { class: 'ed-field' }, [h('span', { text: label }), control]); }
  function textInput(b, key, max, multiline, ph) {
    var el = h(multiline ? 'textarea' : 'input', { maxlength: max, placeholder: ph || '' });
    if (!multiline) el.type = 'text'; else el.rows = 6;
    el.value = b[key] || '';
    el.addEventListener('input', function () { b[key] = el.value; renderCanvas(); });
    return el;
  }
  function choice(b, key, options) {
    var wrap = h('div', { class: 'ed-choice' });
    options.forEach(function (o) {
      wrap.appendChild(h('button', { type: 'button', class: b[key] === o[0] ? 'is-on' : '', text: o[1],
        onclick: function () { b[key] = o[0]; render(); } }));
    });
    return wrap;
  }
  var ALIGNS = [['left', 'Left'], ['center', 'Center'], ['right', 'Right']];
  function range(b, key, min, max, step, unit) {
    var out = h('span', { class: 'ed-range-val', text: b[key] + unit });
    var el = h('input', { type: 'range', min: min, max: max, step: step });
    el.value = b[key];
    el.addEventListener('input', function () { b[key] = parseInt(el.value, 10); out.textContent = b[key] + unit; renderCanvas(); });
    return h('div', { class: 'ed-range' }, [el, out]);
  }
  function renderPanel() {
    panel.textContent = '';
    var b = state.blocks[selected];
    if (!b) { panel.appendChild(h('div', { class: 'ed-panel-empty', text: 'Select a block to edit it.' })); return; }
    panel.appendChild(h('div', { class: 'ed-panel-title', text: b.type.charAt(0).toUpperCase() + b.type.slice(1) }));
    if (b.type === 'heading') {
      panel.appendChild(field('Heading text', textInput(b, 'text', 200, false)));
      panel.appendChild(field('Size', choice(b, 'level', [[1, 'Large'], [2, 'Small']])));
      panel.appendChild(field('Align', choice(b, 'align', ALIGNS)));
    } else if (b.type === 'text') {
      panel.appendChild(field('Text', textInput(b, 'text', 5000, true)));
      panel.appendChild(field('Align', choice(b, 'align', ALIGNS)));
    } else if (b.type === 'button') {
      panel.appendChild(field('Button label', textInput(b, 'label', 60, false)));
      panel.appendChild(field('Link', textInput(b, 'url', 500, false, 'https://')));
      panel.appendChild(field('Align', choice(b, 'align', ALIGNS)));
    } else if (b.type === 'image') {
      var file = h('input', { type: 'file', accept: 'image/png,image/jpeg,image/gif' });
      file.addEventListener('change', function () { if (file.files[0]) loadImage(file.files[0], b); });
      panel.appendChild(field(b.src ? 'Replace picture' : 'Picture (PNG, JPEG or GIF)', file));
      panel.appendChild(field('Description (for people who cannot see images)', textInput(b, 'alt', 200, false)));
      panel.appendChild(field('Width', range(b, 'width', 20, 100, 5, '%')));
      panel.appendChild(field('Align', choice(b, 'align', ALIGNS)));
      panel.appendChild(field('Link when clicked (optional)', textInput(b, 'url', 500, false, 'https://')));
    } else if (b.type === 'spacer') {
      panel.appendChild(field('Height', range(b, 'size', 8, 64, 4, 'px')));
    } else {
      panel.appendChild(h('div', { class: 'ed-panel-empty', text: 'A thin line between sections. Nothing to set.' }));
    }
  }

  /* ── images: shrink in the browser, keep as data inside the design ───────── */
  function dataUrlBytes(u) { var i = u.indexOf(','); return Math.floor((u.length - i - 1) * 3 / 4); }
  function loadImage(file, block) {
    if (!/^image\/(png|jpeg|gif)$/.test(file.type)) { status('Use a PNG, JPEG or GIF picture.', 'error'); return; }
    if (!block.src && imageCount() >= MAX_IMAGES) { status('An email can have at most ' + MAX_IMAGES + ' images.', 'error'); return; }
    var reader = new FileReader();
    reader.onerror = function () { status('That picture could not be read.', 'error'); };
    reader.onload = function () {
      var original = reader.result;
      var img = new Image();
      img.onerror = function () { status('That picture could not be read.', 'error'); };
      img.onload = function () {
        var out = original;
        var big = Math.max(img.width, img.height) > MAX_EDGE;
        // An animated GIF is kept as it is; everything else is shrunk when large.
        if (file.type !== 'image/gif' && (big || file.size > 400 * 1024)) {
          var k = Math.min(1, MAX_EDGE / Math.max(img.width, img.height));
          var c = document.createElement('canvas');
          c.width = Math.round(img.width * k); c.height = Math.round(img.height * k);
          var ctx = c.getContext('2d');
          if (file.type === 'image/jpeg') { ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, c.width, c.height); }
          ctx.drawImage(img, 0, 0, c.width, c.height);
          out = file.type === 'image/png' ? c.toDataURL('image/png') : c.toDataURL('image/jpeg', 0.85);
          if (dataUrlBytes(out) > MAX_IMAGE_BYTES) out = c.toDataURL('image/jpeg', 0.8);
        }
        if (dataUrlBytes(out) > MAX_IMAGE_BYTES) { status('That picture is too large. Each image can be at most 2 MB.', 'error'); return; }
        block.src = out;
        if (!block.alt) block.alt = file.name.replace(/\.[^.]+$/, '').slice(0, 200);
        status('');
        render();
      };
      img.src = original;
    };
    reader.readAsDataURL(file);
  }

  /* ── saved designs ───────────────────────────────────────────────────────── */
  function designJson() { return JSON.stringify({ accent: state.accent, blocks: state.blocks }); }
  async function saveDesign(asNew) {
    var name = nameInput.value.trim();
    if (!name) { status('Give the design a name.', 'error'); nameInput.focus(); return; }
    if (!state.blocks.length) { status('Add at least one block before saving.', 'error'); return; }
    try {
      var d = await CGP_api('/api/email-designs', { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id: asNew ? null : savedId, name: name, design: designJson() }) });
      savedId = d.id;
      status('Design saved as "' + d.name + '".', 'success');
      if (!listEl.hidden) loadList();
    } catch (e) { status(errText(e, 'The design could not be saved.'), 'error'); }
  }
  async function loadList() {
    listEl.textContent = '';
    listEl.appendChild(h('div', { class: 'ed-list-note', text: 'Loading…' }));
    var rows;
    try { rows = await CGP_api('/api/email-designs'); }
    catch (e) { listEl.textContent = ''; listEl.appendChild(h('div', { class: 'ed-list-note', text: errText(e, 'Your designs could not be loaded.') })); return; }
    listEl.textContent = '';
    if (!rows || !rows.length) { listEl.appendChild(h('div', { class: 'ed-list-note', text: 'No saved designs yet. Build one, name it and press Save design.' })); return; }
    rows.forEach(function (r) {
      var actions = h('span', { class: 'ed-list-actions' });
      function normal() {
        actions.textContent = '';
        actions.appendChild(h('button', { type: 'button', text: 'Open', onclick: function () { openDesign(r.id); } }));
        actions.appendChild(h('button', { type: 'button', class: 'ed-danger', text: 'Delete', onclick: confirmDelete }));
      }
      function confirmDelete() {
        actions.textContent = '';
        actions.appendChild(h('span', { text: 'Delete this design? ' }));
        actions.appendChild(h('button', { type: 'button', class: 'ed-danger', text: 'Yes, delete', onclick: async function () {
          try { await CGP_api('/api/email-designs/' + encodeURIComponent(r.id), { method: 'DELETE' });
                if (savedId === r.id) savedId = null; loadList(); }
          catch (e) { status(errText(e, 'The design could not be deleted.'), 'error'); normal(); } } }));
        actions.appendChild(h('button', { type: 'button', text: 'Keep', onclick: normal }));
      }
      normal();
      listEl.appendChild(h('div', { class: 'ed-list-row' }, [
        h('span', { class: 'ed-list-name', text: r.name }),
        h('span', { class: 'ed-list-date', text: String(r.updatedAt || '').slice(0, 10) }),
        actions ]));
    });
  }
  async function openDesign(id) {
    try {
      var d = await CGP_api('/api/email-designs/' + encodeURIComponent(id));
      var parsed = JSON.parse(d.design);
      state = { accent: /^#[0-9a-fA-F]{6}$/.test(parsed.accent || '') ? parsed.accent : '#673147',
                blocks: Array.isArray(parsed.blocks) ? parsed.blocks : [] };
      savedId = d.id; nameInput.value = d.name; accentInput.value = state.accent;
      selected = -1; listEl.hidden = true;
      status('Opened "' + d.name + '".', 'success');
      render();
    } catch (e) { status(errText(e, 'That design could not be opened.'), 'error'); }
  }

  /* ── build once ──────────────────────────────────────────────────────────── */
  function build() {
    if (built) return;
    built = true;
    root = document.getElementById('designerWrap');
    var starter = h('select', { 'aria-label': 'Start from a layout' }, [h('option', { value: '', text: 'Start from a layout…' })]
      .concat(Object.keys(STARTERS).map(function (k) { return h('option', { value: k, text: k }); }))
      .concat([h('option', { value: '__blank', text: 'Blank (clear all)' })]));
    starter.addEventListener('change', function () {
      var v = starter.value; starter.value = '';
      if (!v) return;
      state.blocks = v === '__blank' ? [] : STARTERS[v]();
      selected = -1; savedId = null; status(''); render();
    });
    accentInput = h('input', { type: 'color', 'aria-label': 'Accent colour', title: 'Accent colour for headings and buttons' });
    accentInput.value = state.accent;
    accentInput.addEventListener('input', function () { state.accent = accentInput.value; renderCanvas(); });
    nameInput = h('input', { type: 'text', maxlength: 120, placeholder: 'Design name', 'aria-label': 'Design name' });
    listEl = h('div', { class: 'ed-list', hidden: true });
    statusEl = h('div', { class: 'ed-status', role: 'status' });

    var palette = h('div', { class: 'ed-palette', 'aria-label': 'Blocks' }, TYPES.map(function (t) {
      return h('button', { type: 'button', class: 'ed-chip', draggable: 'true', title: 'Drag onto the email, or tap to add at the end',
        onclick: function () { insert(newBlock(t.type)); },
        ondragstart: function (e) { drag = { kind: 'new', type: t.type }; e.dataTransfer.effectAllowed = 'copy'; try { e.dataTransfer.setData('text/plain', t.type); } catch (x) {} },
        ondragend: function () { drag = null; clearMarker(); }
      }, [h('span', { class: 'ed-chip-icon', text: t.icon, 'aria-hidden': 'true' }), h('span', { text: t.label })]);
    }));

    canvas = h('div', { class: 'ed-canvas', ondragover: onDragOver, ondrop: onDrop,
      ondragleave: function (e) { if (!canvas.contains(e.relatedTarget)) clearMarker(); } });
    panel = h('div', { class: 'ed-panel' });

    root.appendChild(h('div', { class: 'ed-bar' }, [
      starter,
      h('label', { class: 'ed-accent' }, [h('span', { text: 'Colour' }), accentInput]),
      h('span', { class: 'ed-bar-gap' }),
      nameInput,
      h('button', { type: 'button', class: 'ed-btn', text: 'Save design', onclick: function () { saveDesign(false); } }),
      h('button', { type: 'button', class: 'ed-btn ed-btn-quiet', text: 'Save as new', onclick: function () { saveDesign(true); } }),
      h('button', { type: 'button', class: 'ed-btn ed-btn-quiet', text: 'My designs', onclick: function () {
        listEl.hidden = !listEl.hidden; if (!listEl.hidden) loadList(); } })
    ]));
    root.appendChild(listEl);
    root.appendChild(statusEl);
    root.appendChild(palette);
    root.appendChild(h('div', { class: 'ed-work' }, [h('div', { class: 'ed-stage' }, [canvas]), panel]));
  }
  function render() { renderCanvas(); renderPanel(); }

  /* ── page contract ───────────────────────────────────────────────────────── */
  function setMode(mode) {
    active = mode === 'designer';
    if (active) build();
    var simple = document.getElementById('simpleEditorWrap'), wrap = document.getElementById('designerWrap');
    if (simple) simple.hidden = active;
    if (wrap) wrap.hidden = !active;
    ['modeSimpleBtn', 'modeDesignerBtn'].forEach(function (id) {
      var b = document.getElementById(id); if (!b) return;
      var on = (id === 'modeDesignerBtn') === active;
      b.classList.toggle('is-on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false');
    });
    if (active) render();
  }
  async function preview() {
    var d = await CGP_api('/api/email-designs/preview', { method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ design: designJson() }) });
    return d.html;
  }
  function reset() {
    state = { accent: '#673147', blocks: [] }; selected = -1; savedId = null;
    if (built) { nameInput.value = ''; accentInput.value = state.accent; listEl.hidden = true; status(''); render(); }
  }

  window.CGP_emailDesigner = {
    isActive: function () { return active; },
    hasBlocks: function () { return state.blocks.length > 0; },
    designJson: designJson, setMode: setMode, preview: preview, reset: reset,
    _state: function () { return state; }, _insert: function (t, at) { insert(newBlock(t), at); }, _move: move
  };
})();
