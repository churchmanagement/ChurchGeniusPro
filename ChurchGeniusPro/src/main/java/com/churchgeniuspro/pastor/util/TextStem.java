package com.churchgeniuspro.pastor.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A small English stemmer for the sermon search: it reduces a word to a stem so that "forgive",
 * "forgiving", "forgiven" and "forgiveness" all match {@code forgiv}. Deliberately simple (a few
 * suffix rules) — the search runs the stem as a case-insensitive substring match, which works the
 * same on PostgreSQL and on the H2 test database.
 */
public final class TextStem {

    private TextStem() {}

    private static final Set<String> STOP = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "but", "by", "for", "from", "has", "have", "he", "her",
            "his", "i", "in", "into", "is", "it", "its", "me", "my", "of", "on", "or", "our", "she", "so",
            "that", "the", "their", "them", "then", "there", "these", "they", "this", "to", "us", "was",
            "we", "were", "what", "when", "which", "who", "will", "with", "you", "your", "about", "did",
            "do", "does", "how", "had", "been", "preached", "preach", "sermon", "sermons");

    /** The stem of one lower-case word. */
    public static String stem(String word) {
        String w = word.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9']", "").replace("'", "");
        if (w.length() <= 3) return w;
        String[][] rules = {
            {"fulness", "ful"}, {"iveness", "iv"}, {"ousness", "ous"}, {"ness", ""}, {"ments", ""}, {"ment", ""},
            {"ings", ""}, {"ing", ""}, {"ies", "y"}, {"ied", "y"}, {"edly", ""}, {"ed", ""}, {"ly", ""},
            {"es", ""}, {"en", ""}, {"s", ""}
        };
        for (String[] r : rules) {
            if (w.endsWith(r[0]) && w.length() - r[0].length() >= 3) {
                if ("s".equals(r[0]) && w.endsWith("ss")) continue;
                w = w.substring(0, w.length() - r[0].length()) + r[1];
                break;
            }
        }
        if (w.length() > 4 && w.endsWith("e")) w = w.substring(0, w.length() - 1);
        return w;
    }

    /** Search stems of a query: words of 2+ letters, stop words removed, duplicates dropped, at most 12. */
    public static List<String> terms(String query) {
        if (query == null) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String raw : query.toLowerCase(Locale.ROOT).split("[^a-z0-9']+")) {
            String w = raw.replace("'", "");
            if (w.length() < 2 || STOP.contains(w)) continue;
            String s = stem(w);
            if (s.length() >= 2) out.add(s);
            if (out.size() >= 12) break;
        }
        return new ArrayList<>(out);
    }

    /** Stems of a multi-word phrase joined with single spaces, e.g. "fruit of the spirit" → "fruit spirit". */
    public static String phrase(String phrase) {
        return String.join(" ", terms(phrase));
    }
}
