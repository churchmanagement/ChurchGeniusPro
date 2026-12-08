/**
 * chord-transpose.js — chord charts written as text with chords in square brackets
 * (2026-12-08), e.g.  A[G]mazing [C]grace, how [G/B]sweet the [D7]sound
 *
 * window.CGP_chords:
 *   transposeChord(chord, steps, preferFlats) → the chord moved by semitones; the bass note of
 *       a slash chord moves too; anything that is not a chord (N.C., x2) is returned unchanged
 *   transposeKey(key, steps)                  → the key moved, spelled the usual way (Bb, not A#)
 *   steps(fromKey, toKey)                     → semitones from one key to another (0–11)
 *   keys(minor)                               → the twelve keys to offer
 *   parse(text)                               → lines → [{chord, text}] segments, for display
 *   transposeText(text, steps, preferFlats)   → the same chart with every chord moved
 * Pure functions: no DOM, no network.
 */
(function () {
  'use strict';
  var SHARP = ['C', 'C#', 'D', 'D#', 'E', 'F', 'F#', 'G', 'G#', 'A', 'A#', 'B'];
  var FLAT  = ['C', 'Db', 'D', 'Eb', 'E', 'F', 'Gb', 'G', 'Ab', 'A', 'Bb', 'B'];
  /* how each key is normally written */
  var MAJOR = ['C', 'Db', 'D', 'Eb', 'E', 'F', 'F#', 'G', 'Ab', 'A', 'Bb', 'B'];
  var MINOR = ['Cm', 'C#m', 'Dm', 'Ebm', 'Em', 'Fm', 'F#m', 'Gm', 'G#m', 'Am', 'Bbm', 'Bm'];
  var FLAT_KEYS = { 'F': 1, 'Bb': 1, 'Eb': 1, 'Ab': 1, 'Db': 1, 'Gb': 1, 'Dm': 1, 'Gm': 1, 'Cm': 1, 'Fm': 1, 'Bbm': 1, 'Ebm': 1 };
  var NOTE = /^([A-G])(#|b)?/;

  function index(note) {
    var m = NOTE.exec(note || '');
    if (!m) return -1;
    var i = SHARP.indexOf(m[1]);
    if (m[2] === '#') i += 1; else if (m[2] === 'b') i -= 1;
    return (i + 12) % 12;
  }
  function mod(n) { return ((n % 12) + 12) % 12; }
  function moveNote(note, steps, flats) {
    var i = index(note);
    return i < 0 ? note : (flats ? FLAT : SHARP)[mod(i + steps)];
  }
  function transposeChord(chord, steps, flats) {
    if (!chord || !steps) return chord;
    var parts = String(chord).split('/');
    var out = parts.map(function (p) {
      var m = NOTE.exec(p);
      if (!m) return p;                                  // N.C., x2, a bar line…
      return moveNote(m[0], steps, flats) + p.slice(m[0].length);
    });
    return out.join('/');
  }
  function isMinor(key) { return /m$/.test(key || '') && !/maj$/i.test(key || ''); }
  function transposeKey(key, steps) {
    var i = index(key);
    if (i < 0) return key;
    return (isMinor(key) ? MINOR : MAJOR)[mod(i + steps)];
  }
  function steps(fromKey, toKey) {
    var a = index(fromKey), b = index(toKey);
    return a < 0 || b < 0 ? 0 : mod(b - a);
  }
  function prefersFlats(key) { return !!FLAT_KEYS[key]; }
  function keys(minor) { return (minor ? MINOR : MAJOR).slice(); }

  /** One line → segments. A chord sits above the text that follows it. */
  function parseLine(line) {
    var segs = [], re = /\[([^\]\n]*)\]/g, last = 0, m, chord = '';
    while ((m = re.exec(line)) !== null) {
      var before = line.slice(last, m.index);
      if (before || chord) segs.push({ chord: chord, text: before });
      chord = m[1].trim();
      last = re.lastIndex;
    }
    var rest = line.slice(last);
    if (rest || chord) segs.push({ chord: chord, text: rest });
    return segs;
  }
  function parse(text) {
    return String(text || '').replace(/\r\n?/g, '\n').split('\n').map(function (line) {
      var t = line.trim();
      /* a line that is only a label — "Verse 1", "Chorus:", "{Bridge}" — is a heading */
      var heading = /^(\{.*\}|(verse|chorus|bridge|intro|outro|pre-?chorus|tag|ending|instrumental|interlude|refrain)\b[^\[]*)$/i.test(t);
      return { heading: heading, text: heading ? t.replace(/^\{|\}$/g, '') : line, segments: heading ? [] : parseLine(line) };
    });
  }
  function transposeText(text, n, flats) {
    return String(text || '').replace(/\[([^\]\n]*)\]/g, function (all, chord) { return '[' + transposeChord(chord.trim(), n, flats) + ']'; });
  }

  window.CGP_chords = { transposeChord: transposeChord, transposeKey: transposeKey, steps: steps, keys: keys, prefersFlats: prefersFlats,
                        isMinor: isMinor, parse: parse, transposeText: transposeText };
})();
