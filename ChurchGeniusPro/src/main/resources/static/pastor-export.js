/*
 * Pastor's Corner — print and PDF (Phase D, 2026-12-02).
 * Six layouts built from GET /api/pastor/sermons/{id}/export (what this login may read; another
 * pastor's private notes are never included). Verse text comes from the public-domain Bible.
 *   manuscript  full text with every section and the verse text
 *   outline     headings and the first lines of each section
 *   notes       large-print preaching notes (no private notes)
 *   handout     congregation handout: points, passages, discussion questions, blanks
 *   bulletin    half-page bulletin insert: title, passage, summary
 *   slides      one section per page, large type
 * PDF uses jsPDF (loaded on demand); Print opens the browser's print dialog.
 */
(function () {
  'use strict';
  var JSPDF = 'https://cdnjs.cloudflare.com/ajax/libs/jspdf/2.5.1/jspdf.umd.min.js';
  var LAYOUTS = [
    ['manuscript', 'Full manuscript', 'Every section with the verse text.'],
    ['outline', 'Outline', 'Headings and the first lines of each section.'],
    ['notes', 'Preaching notes (large print)', 'For the pulpit. Your private notes are left out.'],
    ['handout', 'Congregation handout', 'Main points, passages, discussion questions and space to write.'],
    ['bulletin', 'Bulletin insert (half page)', 'Title, passage and a short summary.'],
    ['slides', 'Slides', 'One section per page in large type.']
  ];
  var KIND = { INTRODUCTION: 'Introduction', POINT: 'Main point', SUBPOINT: 'Sub-point', ILLUSTRATION: 'Illustration', EXPLANATION: 'Explanation',
               APPLICATION: 'Application', CONCLUSION: 'Conclusion', PRAYER: 'Prayer', DISCUSSION: 'Discussion questions', NOTES: 'Private notes' };

  function esc(s) { return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'); }
  function text(html) { var d = document.createElement('div'); d.innerHTML = html || ''; d.querySelectorAll('p,li,h1,h2,h3,h4,blockquote,br').forEach(function (n) { n.insertAdjacentText('afterend', '\n'); }); return (d.textContent || '').replace(/\n{3,}/g, '\n\n').trim(); }
  function church() { try { return localStorage.getItem('churchName') || ''; } catch (e) { return ''; } }

  /** Builds an abstract document: [{t:'title'|'h'|'p'|'verse'|'small'|'blank'|'page', s:'...'}]. */
  function build(d, layout) {
    var s = d.sermon || {}, out = [], secs = (d.sections || []).filter(function (x) { return x.kind !== 'NOTES' || (layout === 'manuscript' && d.mine); });
    var refs = d.refsWithText || [];
    function add(t, str) { out.push({ t: t, s: str }); }
    var sub = [s.mainRef, s.preachDate, s.preacherName].filter(Boolean).join(' · ');
    if (layout === 'bulletin') {
      add('small', church()); add('title', s.title || 'Sermon'); if (sub) add('small', sub);
      var main = refs.filter(function (r) { return r.role === 'MAIN'; })[0] || refs[0];
      if (main && main.text) add('verse', '“' + main.text + '” — ' + main.label + ' (' + main.translation + ')');
      var intro = secs.filter(function (x) { return x.kind === 'INTRODUCTION'; })[0];
      if (s.subject) add('h', s.subject);
      if (intro) add('p', text(intro.html).slice(0, 600));
      secs.filter(function (x) { return x.kind === 'POINT'; }).forEach(function (x, i) { add('p', (i + 1) + '. ' + (x.title || text(x.html).split('\n')[0])); });
      return out;
    }
    add('small', church()); add('title', s.title || 'Sermon'); if (sub) add('small', sub); if (s.subject) add('small', s.subject);
    if (layout === 'slides') {
      secs.forEach(function (x) { add('page'); add('h', x.title || KIND[x.kind] || ''); add('p', text(x.html).split('\n').slice(0, 6).join('\n')); });
      return out;
    }
    if (layout === 'manuscript' || layout === 'handout') {
      refs.filter(function (r) { return r.text; }).forEach(function (r) { add('verse', '“' + r.text + '” — ' + r.label + ' (' + r.translation + ')'); });
    }
    secs.forEach(function (x, i) {
      var head = x.title || KIND[x.kind] || '';
      var body = text(x.html);
      if (layout === 'outline') { add('h', head); if (body) add('p', body.split('\n')[0].slice(0, 220)); return; }
      if (layout === 'handout') {
        if (x.kind === 'POINT' || x.kind === 'SUBPOINT') { add('h', head); add('blank'); }
        else if (x.kind === 'DISCUSSION') { add('h', head); add('p', body); }
        else if (x.kind === 'APPLICATION') { add('h', head); add('blank'); }
        return;
      }
      add('h', head); if (body) add('p', body);
    });
    if (layout === 'manuscript' && (d.books || []).length) {
      add('h', 'Books used');
      d.books.forEach(function (b) { add('p', b.title + (b.author ? ' — ' + b.author : '') + (b.pages ? ' (p. ' + b.pages + ')' : '')); });
    }
    if (refs.length) add('small', d.bibleNotice || 'Scripture text: public-domain translations.');
    return out;
  }

  function fontSizes(layout) {
    if (layout === 'notes') return { title: 24, h: 18, p: 16, verse: 16, small: 12 };
    if (layout === 'slides') return { title: 34, h: 30, p: 24, verse: 22, small: 14 };
    if (layout === 'bulletin') return { title: 16, h: 12, p: 10.5, verse: 10.5, small: 8.5 };
    return { title: 20, h: 14, p: 11.5, verse: 11, small: 9.5 };
  }

  function toHtml(blocks, layout) {
    var f = fontSizes(layout), h = '';
    blocks.forEach(function (b) {
      if (b.t === 'page') { h += '<div style="page-break-before:always"></div>'; return; }
      if (b.t === 'blank') { h += '<div style="border-bottom:1px solid #999;height:26px;margin:4px 0"></div><div style="border-bottom:1px solid #999;height:26px;margin:4px 0 12px"></div>'; return; }
      var st = { title: 'font-weight:700;font-size:' + f.title + 'pt;margin:4px 0', h: 'font-weight:700;font-size:' + f.h + 'pt;margin:14px 0 4px;color:#673147',
                 p: 'font-size:' + f.p + 'pt;white-space:pre-wrap;margin:4px 0', verse: 'font-size:' + f.verse + 'pt;font-style:italic;margin:6px 0 6px 12px',
                 small: 'font-size:' + f.small + 'pt;color:#666;margin:2px 0' }[b.t];
      h += '<div style="' + st + '">' + esc(b.s) + '</div>';
    });
    var page = layout === 'bulletin' ? '@page{size:5.5in 8.5in;margin:0.5in}' : layout === 'slides' ? '@page{size:landscape;margin:0.6in}' : '@page{margin:0.75in}';
    return '<!DOCTYPE html><html><head><meta charset="utf-8"><title>Sermon</title><style>' + page + 'body{font-family:Georgia,serif;color:#111}</style></head><body>' + h + '</body></html>';
  }

  function loadPdf() {
    if (window.jspdf && window.jspdf.jsPDF) return Promise.resolve(window.jspdf.jsPDF);
    return new Promise(function (ok, bad) {
      var s = document.createElement('script'); s.src = JSPDF;
      s.onload = function () { window.jspdf && window.jspdf.jsPDF ? ok(window.jspdf.jsPDF) : bad(new Error('pdf')); };
      s.onerror = function () { bad(new Error('pdf')); };
      document.head.appendChild(s);
    });
  }

  function pdf(blocks, layout, name) {
    return loadPdf().then(function (JsPDF) {
      var fmt = layout === 'bulletin' ? [396, 612] : 'letter';
      var doc = new JsPDF({ unit: 'pt', format: fmt, orientation: layout === 'slides' ? 'landscape' : 'portrait' });
      var W = doc.internal.pageSize.getWidth(), H = doc.internal.pageSize.getHeight(), m = layout === 'bulletin' ? 36 : 54, y = m;
      var f = fontSizes(layout);
      function need(h) { if (y + h > H - m) { doc.addPage(); y = m; } }
      blocks.forEach(function (b) {
        if (b.t === 'page') { if (y > m) { doc.addPage(); y = m; } return; }
        if (b.t === 'blank') { need(44); doc.setDrawColor(150); doc.line(m, y + 18, W - m, y + 18); doc.line(m, y + 40, W - m, y + 40); y += 52; return; }
        var size = f[b.t] || f.p;
        doc.setFont('times', b.t === 'title' || b.t === 'h' ? 'bold' : b.t === 'verse' ? 'italic' : 'normal');
        doc.setFontSize(size);
        doc.setTextColor(b.t === 'small' ? 100 : b.t === 'h' ? 103 : 17, b.t === 'h' ? 49 : b.t === 'small' ? 100 : 17, b.t === 'h' ? 71 : b.t === 'small' ? 100 : 17);
        var indent = b.t === 'verse' ? 14 : 0;
        var lines = doc.splitTextToSize(String(b.s || ''), W - 2 * m - indent);
        var lh = size * 1.3;
        if (b.t === 'h') y += size * 0.5;
        lines.forEach(function (ln) { need(lh); doc.text(ln, m + indent, y + size); y += lh; });
        y += size * 0.35;
      });
      doc.save(name);
    });
  }

  function slug(s) { return String(s || 'sermon').replace(/[^\w\- ]+/g, '').trim().replace(/\s+/g, '-').slice(0, 60) || 'sermon'; }

  function open(sermonId, saveFirst) {
    var P = window.CGP_pastorSermon;
    var html = '<p class="muted" style="margin-top:0;">Choose a layout, then print it or download a PDF.</p>' +
      LAYOUTS.map(function (l, i) { return '<label style="display:block; border:1px solid #e3d3da; border-radius:10px; padding:8px 10px; margin-bottom:6px; cursor:pointer;"><input type="radio" name="pcLayout" value="' + l[0] + '"' + (i === 0 ? ' checked' : '') + ' /> <b>' + esc(l[1]) + '</b><div class="muted">' + esc(l[2]) + '</div></label>'; }).join('') +
      '<div class="banner err" id="pxErr" hidden></div>' +
      '<div style="display:flex; gap:8px; flex-wrap:wrap; margin-top:10px;"><button class="pc-btn primary" type="button" id="pxPrint">🖨 Print</button><button class="pc-btn" type="button" id="pxPdf">⬇ Download PDF</button></div>';
    P.openModal('Print or download', html);
    function data() {
      var pre = saveFirst ? saveFirst(false, false) : Promise.resolve();
      return pre.then(function () { return P.api('/api/pastor/sermons/' + sermonId + '/export'); });
    }
    function layout() { var x = document.querySelector('input[name="pcLayout"]:checked'); return x ? x.value : 'manuscript'; }
    function err(t) { var e = document.getElementById('pxErr'); e.textContent = t; e.hidden = !t; }
    document.getElementById('pxPrint').addEventListener('click', function () {
      err('');
      var w = window.open('', '_blank');
      if (!w) { err('Allow pop-ups for this site to print.'); return; }
      w.document.write('<p style="font-family:sans-serif">Preparing…</p>');
      data().then(function (d) {
        w.document.open(); w.document.write(toHtml(build(d, layout()), layout())); w.document.close();
        setTimeout(function () { w.focus(); w.print(); }, 300);
      }, function (e) { w.close(); err(P.msg(e, 'The sermon could not be prepared for printing.')); });
    });
    document.getElementById('pxPdf').addEventListener('click', function () {
      var btn = this; err(''); btn.disabled = true;
      data().then(function (d) {
        return pdf(build(d, layout()), layout(), slug((d.sermon || {}).title) + '-' + layout() + '.pdf');
      }).then(function () { btn.disabled = false; }, function (e) { btn.disabled = false; err(e && e.message === 'pdf' ? 'The PDF tool could not be loaded (no internet connection?). Use Print and choose “Save as PDF”.' : P.msg(e, 'The PDF could not be made.')); });
    });
  }

  window.CGP_pastorExport = { open: open, build: build, toHtml: toHtml, LAYOUTS: LAYOUTS };
})();
