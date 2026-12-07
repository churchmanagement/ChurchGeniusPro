/**
 * accounting-export.js — "Export to QuickBooks" on Accounting → Report (2026-12-07).
 *
 * Opens a panel where the church chooses a date range, checks the account names its
 * funds and purposes should use in QuickBooks, previews the totals and downloads the
 * file. Every figure comes from /api/reports/accounting-export; nothing is calculated
 * here. All text is written with textContent.
 */
(function () {
  'use strict';
  var API = '/api/reports/accounting-export';
  var overlay = null, state = { config: null };

  function el(tag, attrs, text) {
    var e = document.createElement(tag);
    if (attrs) Object.keys(attrs).forEach(function (k) {
      if (k === 'class') e.className = attrs[k];
      else if (k === 'style') e.style.cssText = attrs[k];
      else e.setAttribute(k, attrs[k]);
    });
    if (text != null) e.textContent = text;
    return e;
  }
  function money(v) { var n = Number(v || 0); return (n < 0 ? '-$' : '$') + Math.abs(n).toFixed(2).replace(/\B(?=(\d{3})+(?!\d))/g, ','); }
  function iso(d) { return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0'); }

  var CSS = '.ax-overlay{position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:1200;display:flex;align-items:flex-start;justify-content:center;padding:24px 12px;overflow-y:auto;}'
    + '.ax-box{background:#fff;border-radius:14px;max-width:760px;width:100%;box-shadow:0 12px 40px rgba(0,0,0,.25);}'
    + '.ax-head{display:flex;justify-content:space-between;align-items:center;padding:18px 22px;border-bottom:1px solid #eee;}'
    + '.ax-head h2{font-size:18px;color:#673147;margin:0;}'
    + '.ax-close{font-size:22px;color:#777;min-width:44px;min-height:44px;}'
    + '.ax-body{padding:18px 22px 22px;font-size:14px;color:#333;}'
    + '.ax-body h3{font-size:14px;color:#673147;margin:18px 0 8px;}'
    + '.ax-row{display:flex;flex-wrap:wrap;gap:12px;align-items:flex-end;}'
    + '.ax-row label{display:block;font-size:12px;font-weight:600;color:#555;}'
    + '.ax-body input[type=date],.ax-body input[type=text]{padding:9px 10px;border:1.5px solid #d8d8e0;border-radius:8px;font:inherit;font-size:14px;min-height:40px;}'
    + '.ax-body input[type=text]{width:100%;}'
    + '.ax-help{font-size:12.5px;color:#777;line-height:1.55;margin:6px 0 0;}'
    + '.ax-map{width:100%;border-collapse:collapse;}'
    + '.ax-map td{padding:5px 6px 5px 0;vertical-align:middle;font-size:13.5px;}'
    + '.ax-map td:first-child{width:42%;color:#444;}'
    + '.ax-btn{background:#673147;color:#fff;border-radius:8px;padding:10px 18px;font-weight:600;font-size:14px;min-height:44px;}'
    + '.ax-btn.sec{background:#fff;color:#673147;border:1.5px solid #673147;}'
    + '.ax-btn:disabled{opacity:.55;cursor:not-allowed;}'
    + '.ax-sum{background:#fafafc;border:1px solid #e6e6ee;border-radius:10px;padding:12px 14px;margin-top:14px;line-height:1.8;}'
    + '.ax-sum .r{display:flex;justify-content:space-between;gap:12px;}'
    + '.ax-msg{margin-top:12px;font-size:13.5px;}.ax-msg.err{color:#c62828;}.ax-msg.ok{color:#256b38;}'
    + '.ax-actions{display:flex;flex-wrap:wrap;gap:10px;margin-top:16px;}';

  function api(path, opts) {
    return fetch(API + path, Object.assign({ credentials: 'same-origin' }, opts || {})).then(function (r) {
      return r.json().catch(function () { return {}; }).then(function (d) {
        if (!r.ok) throw new Error(d.error || d.message || 'Something went wrong. Please try again.');
        return d;
      });
    });
  }

  function msg(kind, text) {
    var m = document.getElementById('axMsg');
    if (!m) return;
    m.className = 'ax-msg' + (kind ? ' ' + kind : '');
    m.textContent = text || '';
  }

  function query() {
    var mode = document.querySelector('input[name=axMode]:checked');
    return '?from=' + encodeURIComponent(document.getElementById('axFrom').value)
         + '&to=' + encodeURIComponent(document.getElementById('axTo').value)
         + '&mode=' + (mode ? mode.value : 'DAILY') + '&format=QBO';
  }

  function mapTable(title, rows, kind, help) {
    var wrap = el('div');
    wrap.appendChild(el('h3', null, title));
    if (!rows.length) { wrap.appendChild(el('p', { class: 'ax-help' }, 'None set up yet.')); return wrap; }
    var t = el('table', { class: 'ax-map' });
    rows.forEach(function (r) {
      var tr = el('tr');
      tr.appendChild(el('td', null, r.label));
      var td = el('td');
      var inp = el('input', { type: 'text', maxlength: '200', 'data-ax-kind': kind, 'data-ax-id': String(r.id), 'aria-label': 'QuickBooks account for ' + r.label });
      inp.value = r.accountName || '';
      td.appendChild(inp);
      tr.appendChild(td);
      t.appendChild(tr);
    });
    wrap.appendChild(t);
    if (help) wrap.appendChild(el('p', { class: 'ax-help' }, help));
    return wrap;
  }

  function collect(kind) {
    var out = {};
    overlay.querySelectorAll('input[data-ax-kind="' + kind + '"]').forEach(function (i) { out[i.getAttribute('data-ax-id')] = i.value; });
    return out;
  }

  function saveNames() {
    return api('/config', { method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ format: 'QBO', bankAccount: document.getElementById('axBank').value,
                             income: collect('income'), expense: collect('expense') }) });
  }

  function showPreview(d) {
    var box = document.getElementById('axSum');
    box.textContent = '';
    box.style.display = '';
    [['Income entries', d.incomeCount + '  ·  ' + money(d.incomeTotal)],
     ['Expense entries', d.expenseCount + '  ·  ' + money(d.expenseTotal)],
     ['Journal entries in the file', String(d.journals)],
     ['Rows', d.rows + (d.files > 1 ? '  (split into ' + d.files + ' files, zipped)' : '')],
     ['Debits equal credits', d.balanced ? 'Yes' : 'No']].forEach(function (p) {
      var r = el('div', { class: 'r' }); r.appendChild(el('span', null, p[0])); r.appendChild(el('strong', null, p[1])); box.appendChild(r);
    });
    if (d.defaultedAccounts && d.defaultedAccounts.length) {
      box.appendChild(el('p', { class: 'ax-help' }, 'Using its own name because no account name is saved: ' + d.defaultedAccounts.slice(0, 12).join('; ')
        + (d.defaultedAccounts.length > 12 ? '; and ' + (d.defaultedAccounts.length - 12) + ' more' : '') + '.'));
    }
    document.getElementById('axDownload').disabled = !(d.journals > 0 && d.balanced);
    if (!d.journals) msg('', 'There is no income or expense in that date range.');
  }

  function build(cfg) {
    var body = overlay.querySelector('.ax-body');
    body.textContent = '';
    var now = new Date(), first = new Date(now.getFullYear(), now.getMonth() - 1, 1), last = new Date(now.getFullYear(), now.getMonth(), 0);

    body.appendChild(el('p', { class: 'ax-help', style: 'margin-top:0;' },
      'Creates a journal-entries file that QuickBooks Online imports under Settings → Import data → Journal entries. '
      + 'Nothing in Church Genius Pro is changed by exporting.'));

    var row = el('div', { class: 'ax-row' });
    var lf = el('label', null, 'From'); var from = el('input', { type: 'date', id: 'axFrom' }); from.value = iso(first); lf.appendChild(el('br')); lf.appendChild(from);
    var lt = el('label', null, 'To'); var to = el('input', { type: 'date', id: 'axTo' }); to.value = iso(last); lt.appendChild(el('br')); lt.appendChild(to);
    row.appendChild(lf); row.appendChild(lt);
    body.appendChild(row);

    body.appendChild(el('h3', null, 'How much detail'));
    [['DAILY', 'Daily totals (recommended)', 'One entry per day for giving and one for expenses, totalled by account and payment method. No contributor names leave Church Genius Pro.'],
     ['DETAIL', 'Every transaction', 'One entry per income or expense line, with the contributor, reference and note in the description.']].forEach(function (m, i) {
      var lab = el('label', { style: 'display:flex;gap:10px;align-items:flex-start;margin:6px 0;cursor:pointer;min-height:44px;' });
      var r = el('input', { type: 'radio', name: 'axMode', value: m[0], style: 'margin-top:3px;width:18px;height:18px;' }); if (i === 0) r.checked = true;
      var txt = el('span'); txt.appendChild(el('strong', null, m[1])); txt.appendChild(el('br')); txt.appendChild(el('span', { class: 'ax-help' }, m[2]));
      lab.appendChild(r); lab.appendChild(txt); body.appendChild(lab);
    });

    body.appendChild(el('h3', null, 'Bank account in QuickBooks'));
    var bank = el('input', { type: 'text', id: 'axBank', maxlength: '200', 'aria-label': 'Bank account name in QuickBooks' }); bank.value = cfg.bankAccount || '';
    body.appendChild(bank);
    body.appendChild(el('p', { class: 'ax-help' }, 'The account deposits go into and payments come out of, exactly as it is named in QuickBooks.'));

    body.appendChild(mapTable('Income: fund → QuickBooks account', cfg.income || [], 'income'));
    body.appendChild(mapTable('Expenses: purpose → QuickBooks account', cfg.expense || [], 'expense',
      'Each name must match an account that already exists in QuickBooks. For a sub-account type Parent:Sub. Leave a box empty to use the fund or purpose name.'));

    var actions = el('div', { class: 'ax-actions' });
    var bSave = el('button', { type: 'button', class: 'ax-btn sec' }, 'Save account names');
    var bPrev = el('button', { type: 'button', class: 'ax-btn sec' }, 'Check totals');
    var bDown = el('button', { type: 'button', class: 'ax-btn', id: 'axDownload' }, 'Download for QuickBooks');
    bDown.disabled = true;
    actions.appendChild(bSave); actions.appendChild(bPrev); actions.appendChild(bDown);
    body.appendChild(actions);
    body.appendChild(el('div', { class: 'ax-sum', id: 'axSum', style: 'display:none;', 'aria-live': 'polite' }));
    body.appendChild(el('div', { class: 'ax-msg', id: 'axMsg', role: 'status' }));

    bSave.addEventListener('click', function () {
      msg('', 'Saving…');
      saveNames().then(function () { msg('ok', 'Account names saved.'); }).catch(function (e) { msg('err', e.message); });
    });
    bPrev.addEventListener('click', function () {
      msg('', 'Checking…');
      // The names on screen are what the file will use, so they are saved first.
      saveNames().then(function () { return api('/preview' + query()); })
        .then(function (d) { msg('', ''); showPreview(d); })
        .catch(function (e) { msg('err', e.message); });
    });
    bDown.addEventListener('click', function () {
      msg('', 'Preparing the file…');
      saveNames().then(function () { return fetch(API + '/download' + query(), { credentials: 'same-origin' }); })
        .then(function (r) {
          if (!r.ok) return r.json().catch(function () { return {}; }).then(function (d) { throw new Error(d.error || 'The file could not be prepared.'); });
          var name = /filename="([^"]+)"/.exec(r.headers.get('Content-Disposition') || '');
          return r.blob().then(function (b) {
            var a = document.createElement('a');
            a.href = URL.createObjectURL(b); a.download = name ? name[1] : 'quickbooks-export.csv';
            document.body.appendChild(a); a.click(); a.remove();
            setTimeout(function () { URL.revokeObjectURL(a.href); }, 4000);
            msg('ok', 'Downloaded. In QuickBooks Online choose Settings → Import data → Journal entries.');
          });
        })
        .catch(function (e) { msg('err', e.message); });
    });
    [from, to].forEach(function (i) { i.addEventListener('change', function () { document.getElementById('axDownload').disabled = true; document.getElementById('axSum').style.display = 'none'; }); });
    overlay.querySelectorAll('input[name=axMode]').forEach(function (i) { i.addEventListener('change', function () { document.getElementById('axDownload').disabled = true; document.getElementById('axSum').style.display = 'none'; }); });
  }

  function close() { if (overlay) { overlay.remove(); overlay = null; } }

  function open() {
    if (overlay) return;
    if (!document.getElementById('axStyle')) { var st = el('style', { id: 'axStyle' }); st.textContent = CSS; document.head.appendChild(st); }
    overlay = el('div', { class: 'ax-overlay', role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': 'axTitle' });
    var box = el('div', { class: 'ax-box' });
    var head = el('div', { class: 'ax-head' });
    head.appendChild(el('h2', { id: 'axTitle' }, 'Export to QuickBooks'));
    var x = el('button', { type: 'button', class: 'ax-close', 'aria-label': 'Close', title: 'Close' }, '×');
    x.addEventListener('click', close);
    head.appendChild(x);
    box.appendChild(head);
    box.appendChild(el('div', { class: 'ax-body' }, 'Loading…'));
    overlay.appendChild(box);
    overlay.addEventListener('click', function (e) { if (e.target === overlay) close(); });
    document.addEventListener('keydown', function esc(e) { if (e.key === 'Escape') { close(); document.removeEventListener('keydown', esc); } });
    document.body.appendChild(overlay);
    api('/config?format=QBO').then(function (cfg) { state.config = cfg; build(cfg); x.focus(); })
      .catch(function (e) { overlay.querySelector('.ax-body').textContent = e.message; });
  }

  window.CGP_openAccountingExport = open;
})();
