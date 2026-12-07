/**
 * table-export.js — "Export CSV" on every list (2026-12-07).
 *
 * Adds a small Export CSV button above each data table in the page content. It
 * exports exactly the rows the page is showing right now — the same data, filters
 * and permissions as the screen; it makes no request of its own, so it can never
 * reach anything the user cannot already see. On a paged list that means the rows
 * currently loaded.
 *
 * Left out: columns with no heading or headed Action(s) (checkboxes, buttons), rows
 * that are a single spanning cell (messages, detail panels) and hidden rows/columns.
 * A table opts out with data-cgp-export="off"; calendars and layout tables (no
 * <thead>, or fewer than three headings) are never touched.
 *
 * A cell that a spreadsheet would run as a formula (= + - @ at the start, unless it
 * is simply a number) is written with a leading apostrophe, so opening the file in
 * Excel cannot execute anything a person typed into a name or note.
 *
 * Loaded by shell.js on pages with the staff shell.
 */
(function () {
  'use strict';
  if (window.CGP_TABLE_EXPORT) return;
  window.CGP_TABLE_EXPORT = true;

  var SKIP_HEAD = /^(actions?|select|edit|delete|remove|image|photo|#?)$/i;
  var NUMBER = /^[-+]?\$?\s?[\d,]*\.?\d+%?$/;

  function clean(s) { return String(s == null ? '' : s).replace(/\s+/g, ' ').trim(); }

  /** Neutralise spreadsheet formulas; keep plain numbers (including negatives) as they are. */
  function safe(v) {
    if (v && /^[=+\-@\t\r]/.test(v) && !NUMBER.test(v)) return "'" + v;
    return v;
  }

  function csvCell(v) {
    v = safe(clean(v));
    return /[",\r\n]/.test(v) || /^\s|\s$/.test(v) ? '"' + v.replace(/"/g, '""') + '"' : v;
  }

  function headerRow(table) {
    return table.tHead && table.tHead.rows.length ? table.tHead.rows[table.tHead.rows.length - 1] : null;
  }

  function shown(node) {
    return !!node && node.style.display !== 'none' && !node.hidden && window.getComputedStyle(node).display !== 'none';
  }

  /** Column index → heading, for the columns worth exporting. */
  function columns(table) {
    var row = headerRow(table), out = [];
    if (!row) return out;
    var col = 0;
    for (var i = 0; i < row.cells.length; i++) {
      var c = row.cells[i], text = clean(c.textContent), span = c.colSpan || 1;
      if (span === 1 && text && !SKIP_HEAD.test(text) && shown(c)) out.push({ index: col, label: text });
      col += span;
    }
    return out;
  }

  function cellText(td) {
    var text = clean(td.innerText != null ? td.innerText : td.textContent);
    if (text) return text;
    var input = td.querySelector('input[type=text], input[type=number], input[type=date], select, textarea');
    if (input) return clean(input.tagName === 'SELECT' && input.selectedIndex >= 0 ? input.options[input.selectedIndex].text : input.value);
    return '';
  }

  function toCsv(table) {
    var cols = columns(table);
    var lines = [cols.map(function (c) { return csvCell(c.label); }).join(',')];
    var count = 0;
    for (var b = 0; b < table.tBodies.length; b++) {
      var rows = table.tBodies[b].rows;
      for (var r = 0; r < rows.length; r++) {
        var tr = rows[r];
        if (!shown(tr)) continue;
        if (tr.cells.length === 1 && (tr.cells[0].colSpan || 1) > 1) continue;      // message / detail row
        if (tr.parentNode.parentNode !== table) continue;                            // a nested table's row
        var byCol = {}, col = 0;
        for (var c = 0; c < tr.cells.length; c++) { byCol[col] = tr.cells[c]; col += tr.cells[c].colSpan || 1; }
        lines.push(cols.map(function (cdef) { return byCol[cdef.index] ? csvCell(cellText(byCol[cdef.index])) : ''; }).join(','));
        count++;
      }
    }
    return { text: lines.join('\r\n') + '\r\n', rows: count };
  }

  function fileName() {
    var base = clean((document.title || 'export').split(/[|—–-]/)[0]).toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '') || 'export';
    var d = new Date();
    return base + '-' + d.getFullYear() + String(d.getMonth() + 1).padStart(2, '0') + String(d.getDate()).padStart(2, '0') + '.csv';
  }

  function download(table, btn) {
    var out = toCsv(table);
    if (!out.rows) { flash(btn, 'Nothing to export'); return; }
    var blob = new Blob(['﻿' + out.text], { type: 'text/csv;charset=utf-8' });      // BOM: Excel reads UTF-8
    var a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = fileName();
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(function () { URL.revokeObjectURL(a.href); }, 4000);
    flash(btn, out.rows + (out.rows === 1 ? ' row exported' : ' rows exported'));
  }

  function flash(btn, text) {
    var old = btn.getAttribute('data-label');
    btn.textContent = text;
    setTimeout(function () { btn.textContent = old; }, 2200);
  }

  function eligible(table) {
    if (table.getAttribute('data-cgp-export') === 'off' || table.closest('[data-cgp-export="off"]')) return false;
    if (!table.closest('.page-content')) return false;
    if (table.closest('table') !== table && table.parentNode.closest('table')) return false;     // nested
    if (columns(table).length < 3) return false;
    var parent = table.parentNode;
    if (!parent) return false;
    var disp = window.getComputedStyle(parent).display;
    if (disp.indexOf('flex') !== -1 || disp.indexOf('grid') !== -1) return false;                 // would disturb the layout
    return true;
  }

  function hasRows(table) {
    for (var b = 0; b < table.tBodies.length; b++) {
      var rows = table.tBodies[b].rows;
      for (var r = 0; r < rows.length; r++) {
        if (!(rows[r].cells.length === 1 && (rows[r].cells[0].colSpan || 1) > 1)) return true;
      }
    }
    return false;
  }

  function attach(table) {
    var bar = table.previousElementSibling && table.previousElementSibling.classList.contains('cgp-export-bar')
      ? table.previousElementSibling : null;
    if (!eligible(table)) { if (bar) bar.remove(); return; }
    if (!bar) {
      bar = document.createElement('div');
      bar.className = 'cgp-export-bar';
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'cgp-export-btn';
      btn.textContent = 'Export CSV';
      btn.setAttribute('data-label', 'Export CSV');
      btn.title = 'Download the rows shown here as a spreadsheet file';
      btn.addEventListener('click', function () { download(table, btn); });
      bar.appendChild(btn);
      table.parentNode.insertBefore(bar, table);
    }
    var want = hasRows(table) ? '' : 'none';
    if (bar.style.display !== want) bar.style.display = want;
  }

  function scan() {
    var tables = document.querySelectorAll('.page-content table');
    for (var i = 0; i < tables.length; i++) {
      try { attach(tables[i]); } catch (e) { /* presentation only */ }
    }
  }

  var timer = null;
  function schedule() { if (!timer) timer = setTimeout(function () { timer = null; scan(); }, 150); }

  function start() {
    if (!document.querySelector('.page-content')) return;
    var st = document.createElement('style');
    st.textContent = '.cgp-export-bar{display:flex;justify-content:flex-end;margin:0 0 6px;}'
      + '.cgp-export-btn{background:#fff;color:#673147;border:1px solid #c9b3bd;border-radius:6px;padding:5px 12px;font:inherit;font-size:12.5px;font-weight:600;cursor:pointer;}'
      + '.cgp-export-btn:hover,.cgp-export-btn:focus-visible{background:#faf5f7;border-color:#673147;outline:none;}'
      + '@media print{.cgp-export-bar{display:none !important;}}';
    document.head.appendChild(st);
    scan();
    if (window.MutationObserver) new MutationObserver(schedule).observe(document.body, { childList: true, subtree: true });
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();

  window.CGP_tableToCsv = function (table) { return toCsv(table).text; };     // for tests
})();
