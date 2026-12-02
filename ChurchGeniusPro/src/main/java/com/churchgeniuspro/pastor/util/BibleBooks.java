package com.churchgeniuspro.pastor.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The 66 books of the Protestant canon with their chapter counts, and a parser for references such
 * as "John 3:16", "1 Cor 13:4-7", "Psalm 23" or "Rom. 8:28–30". Pastor's Corner stores references as
 * structured fields (book number, chapter, verse range) — never as free text — so they can be
 * searched exactly and, from Phase D, checked against the bundled public-domain Bible text.
 *
 * <p>Verse numbers are not validated here (that needs the Bible text, Phase D); book and chapter are.
 */
public final class BibleBooks {

    private BibleBooks() {}

    /** A parsed reference. {@code verseFrom}/{@code verseTo} are null for a whole chapter. */
    public record Ref(int bookNo, int chapter, Integer verseFrom, Integer verseTo) {
        public String label() {
            StringBuilder b = new StringBuilder(name(bookNo)).append(' ').append(chapter);
            if (verseFrom != null) {
                b.append(':').append(verseFrom);
                if (verseTo != null && !verseTo.equals(verseFrom)) b.append('-').append(verseTo);
            }
            return b.toString();
        }

        /** True when the two references share at least one verse (a whole chapter overlaps every verse of it). */
        public boolean overlaps(Ref o) {
            if (o == null || o.bookNo != bookNo || o.chapter != chapter) return false;
            if (verseFrom == null || o.verseFrom == null) return true;
            int aTo = verseTo == null ? verseFrom : verseTo;
            int bTo = o.verseTo == null ? o.verseFrom : o.verseTo;
            return verseFrom <= bTo && o.verseFrom <= aTo;
        }
    }

    private static final String[] NAMES = {
        "Genesis", "Exodus", "Leviticus", "Numbers", "Deuteronomy", "Joshua", "Judges", "Ruth",
        "1 Samuel", "2 Samuel", "1 Kings", "2 Kings", "1 Chronicles", "2 Chronicles", "Ezra", "Nehemiah",
        "Esther", "Job", "Psalms", "Proverbs", "Ecclesiastes", "Song of Solomon", "Isaiah", "Jeremiah",
        "Lamentations", "Ezekiel", "Daniel", "Hosea", "Joel", "Amos", "Obadiah", "Jonah", "Micah", "Nahum",
        "Habakkuk", "Zephaniah", "Haggai", "Zechariah", "Malachi",
        "Matthew", "Mark", "Luke", "John", "Acts", "Romans", "1 Corinthians", "2 Corinthians", "Galatians",
        "Ephesians", "Philippians", "Colossians", "1 Thessalonians", "2 Thessalonians", "1 Timothy",
        "2 Timothy", "Titus", "Philemon", "Hebrews", "James", "1 Peter", "2 Peter", "1 John", "2 John",
        "3 John", "Jude", "Revelation"
    };

    private static final int[] CHAPTERS = {
        50, 40, 27, 36, 34, 24, 21, 4, 31, 24, 22, 25, 29, 36, 10, 13, 10, 42, 150, 31, 12, 8, 66, 52, 5,
        48, 12, 14, 3, 9, 1, 4, 7, 3, 3, 3, 2, 14, 4,
        28, 16, 24, 21, 28, 16, 16, 13, 6, 6, 4, 4, 5, 3, 6, 4, 3, 1, 13, 5, 5, 3, 5, 1, 1, 1, 22
    };

    /** Extra spellings and abbreviations (lower case, no dots). */
    private static final String[][] ALIASES = {
        {"gen", "ge", "gn"}, {"exod", "exo", "ex"}, {"lev", "le", "lv"}, {"num", "nu", "nm"},
        {"deut", "dt", "de"}, {"josh", "jos"}, {"judg", "jdg", "jg"}, {"ru", "rth"},
        {"1 sam", "1 sa", "1sam", "1sa", "i samuel"}, {"2 sam", "2 sa", "2sam", "2sa", "ii samuel"},
        {"1 kgs", "1 ki", "1kgs", "1ki", "i kings"}, {"2 kgs", "2 ki", "2kgs", "2ki", "ii kings"},
        {"1 chron", "1 chr", "1 ch", "1chr", "i chronicles"}, {"2 chron", "2 chr", "2 ch", "2chr", "ii chronicles"},
        {"ezr"}, {"neh", "ne"}, {"esth", "est", "es"}, {"jb"},
        {"psalm", "ps", "psa", "pss", "psm"}, {"prov", "pro", "prv", "pr"}, {"eccl", "eccles", "ecc", "qoheleth"},
        {"song of songs", "song", "sos", "canticles", "so"}, {"isa", "is"}, {"jer", "je"}, {"lam", "la"},
        {"ezek", "eze", "ezk"}, {"dan", "da", "dn"}, {"hos", "ho"}, {"joe", "jl"}, {"am"}, {"obad", "ob"},
        {"jon", "jnh"}, {"mic", "mc"}, {"nah", "na"}, {"hab", "hb"}, {"zeph", "zep", "zp"}, {"hag", "hg"},
        {"zech", "zec", "zc"}, {"mal", "ml"},
        {"matt", "mt", "mat"}, {"mk", "mrk", "mar"}, {"lk", "luk"}, {"jn", "jhn", "joh"}, {"ac", "act"},
        {"rom", "ro", "rm"}, {"1 cor", "1 co", "1cor", "1co", "i corinthians"}, {"2 cor", "2 co", "2cor", "2co", "ii corinthians"},
        {"gal", "ga"}, {"eph", "ephes"}, {"phil", "php", "pp"}, {"col", "co"},
        {"1 thess", "1 th", "1thess", "1th", "i thessalonians"}, {"2 thess", "2 th", "2thess", "2th", "ii thessalonians"},
        {"1 tim", "1 ti", "1tim", "1ti", "i timothy"}, {"2 tim", "2 ti", "2tim", "2ti", "ii timothy"},
        {"tit", "ti"}, {"philem", "phm", "pm"}, {"heb"}, {"jas", "jm"},
        {"1 pet", "1 pe", "1pet", "1pe", "i peter"}, {"2 pet", "2 pe", "2pet", "2pe", "ii peter"},
        {"1 jn", "1 jo", "1jn", "1john", "i john"}, {"2 jn", "2 jo", "2jn", "2john", "ii john"},
        {"3 jn", "3 jo", "3jn", "3john", "iii john"}, {"jud", "jde"}, {"rev", "re", "revelations", "apocalypse"}
    };

    private static final Map<String, Integer> LOOKUP = new HashMap<>();
    static {
        for (int i = 0; i < NAMES.length; i++) {
            LOOKUP.put(NAMES[i].toLowerCase(Locale.ROOT), i + 1);
            LOOKUP.put(NAMES[i].toLowerCase(Locale.ROOT).replace(" ", ""), i + 1);
            for (String a : ALIASES[i]) {
                LOOKUP.put(a, i + 1);
                LOOKUP.put(a.replace(" ", ""), i + 1);
            }
        }
    }

    /** "John 3:16-18", "1 Cor 13", "Ps 23:1–6", "Romans 8:28,29" (only the first range is kept). */
    private static final Pattern REF = Pattern.compile(
            "^\\s*((?:[1-3]|i{1,3})\\s*)?([a-z][a-z .]*?)\\.?\\s+(\\d{1,3})(?:\\s*[:.]\\s*(\\d{1,3})(?:\\s*[-–—]\\s*(\\d{1,3}))?)?\\s*(?:[,;].*)?$",
            Pattern.CASE_INSENSITIVE);

    public static int count() { return NAMES.length; }

    /** Book name for 1..66, or "" when out of range. */
    public static String name(int bookNo) {
        return bookNo >= 1 && bookNo <= NAMES.length ? NAMES[bookNo - 1] : "";
    }

    /** Chapter count for 1..66, or 0. */
    public static int chapters(int bookNo) {
        return bookNo >= 1 && bookNo <= CHAPTERS.length ? CHAPTERS[bookNo - 1] : 0;
    }

    /** Book number for a name or abbreviation, or 0. */
    public static int bookNo(String name) {
        if (name == null) return 0;
        String k = name.toLowerCase(Locale.ROOT).replace(".", "").replaceAll("\\s+", " ").trim();
        Integer n = LOOKUP.get(k);
        if (n == null) n = LOOKUP.get(k.replace(" ", ""));
        return n == null ? 0 : n;
    }

    /** All books as {no, name, chapters} for pickers. */
    public static List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < NAMES.length; i++) {
            out.add(Map.of("no", i + 1, "name", NAMES[i], "chapters", CHAPTERS[i]));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Parses a reference. Returns null when the book is unknown, the chapter does not exist in that
     * book, or the verse range is backwards.
     */
    public static Ref parse(String text) {
        if (text == null || text.length() > 80) return null;
        Matcher m = REF.matcher(text.trim());
        if (!m.matches()) return null;
        String raw = m.group(1) == null ? "" : m.group(1);
        String prefix = raw.trim().toLowerCase(Locale.ROOT);
        // "Isaiah" also matches a Roman-numeral prefix ("I" + "saiah"), so the text as typed is tried first.
        int no = bookNo(raw + m.group(2).trim());
        if (no == 0 && !prefix.isEmpty()) {
            prefix = switch (prefix) { case "i" -> "1"; case "ii" -> "2"; case "iii" -> "3"; default -> prefix; };
            no = bookNo(prefix + " " + m.group(2).trim());
        }
        if (no == 0) return null;
        // One-chapter books (Obadiah, Philemon, 2 John, 3 John, Jude): "Jude 3" means verse 3.
        if (CHAPTERS[no - 1] == 1 && m.group(4) == null && Integer.parseInt(m.group(3)) > 1) {
            return of(no, 1, Integer.valueOf(m.group(3)), null);
        }
        return of(no, Integer.parseInt(m.group(3)),
                m.group(4) == null ? null : Integer.valueOf(m.group(4)),
                m.group(5) == null ? null : Integer.valueOf(m.group(5)));
    }

    /** A validated reference from structured fields, or null when invalid. */
    public static Ref of(int bookNo, int chapter, Integer verseFrom, Integer verseTo) {
        if (bookNo < 1 || bookNo > NAMES.length) return null;
        if (chapter < 1 || chapter > CHAPTERS[bookNo - 1]) return null;
        if (verseFrom == null && verseTo != null) return null;
        if (verseFrom != null && (verseFrom < 1 || verseFrom > 176)) return null;
        if (verseTo != null && (verseTo < verseFrom || verseTo > 176)) return null;
        if (verseTo != null && verseTo.equals(verseFrom)) verseTo = null;
        return new Ref(bookNo, chapter, verseFrom, verseTo);
    }
}
