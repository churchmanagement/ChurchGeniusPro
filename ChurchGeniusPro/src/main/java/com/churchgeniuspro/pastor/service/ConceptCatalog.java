package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.TextStem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The curated concept list ({@code classpath:pastor/concepts.json}) used by concept search: a
 * search for "forgiveness" also finds sermons that speak of mercy, pardon or reconciliation, or that
 * preach from Luke 15:11-32. Written by hand, never AI-generated; same for every church.
 */
@Component
public class ConceptCatalog {

    public record Theme(String name, List<String> terms, List<String> passages) {}

    /** The themes a query matched, and everything they expand to. */
    public record Expansion(List<String> themes, List<String> stems, List<BibleBooks.Ref> passages) {
        public boolean isEmpty() { return themes.isEmpty(); }
    }

    private final List<Theme> themes;

    public ConceptCatalog() {
        this.themes = load();
    }

    public List<Theme> themes() { return themes; }

    static List<Theme> load() {
        try (InputStream in = ConceptCatalog.class.getResourceAsStream("/pastor/concepts.json")) {
            if (in == null) throw new IllegalStateException("pastor/concepts.json is missing");
            JsonNode root = new ObjectMapper().readTree(in);
            List<Theme> out = new ArrayList<>();
            for (JsonNode t : root.path("themes")) {
                List<String> terms = new ArrayList<>();
                t.path("terms").forEach(x -> terms.add(x.asText()));
                List<String> passages = new ArrayList<>();
                t.path("passages").forEach(x -> passages.add(x.asText()));
                out.add(new Theme(t.path("theme").asText(), List.copyOf(terms), List.copyOf(passages)));
            }
            return List.copyOf(out);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("pastor/concepts.json could not be read", e);
        }
    }

    /**
     * Themes whose name or any term matches the query (compared by stems; a multi-word term matches
     * when all its words are in the query). Returns the union of their stems and passages.
     */
    public Expansion expand(String query) {
        List<String> q = TextStem.terms(query);
        Set<String> qs = new LinkedHashSet<>(q);
        String qPhrase = " " + String.join(" ", q) + " ";
        List<String> matched = new ArrayList<>();
        Set<String> stems = new LinkedHashSet<>(q);
        Set<String> refLabels = new LinkedHashSet<>();
        List<BibleBooks.Ref> refs = new ArrayList<>();
        if (qs.isEmpty()) return new Expansion(List.of(), List.of(), List.of());
        for (Theme t : themes) {
            boolean hit = matches(TextStem.phrase(t.name()), qs, qPhrase);
            for (String term : t.terms()) if (!hit && matches(TextStem.phrase(term), qs, qPhrase)) hit = true;
            if (!hit) continue;
            matched.add(t.name());
            for (String term : t.terms()) {
                String p = TextStem.phrase(term);
                if (!p.isEmpty() && !p.contains(" ")) stems.add(p);       // single words widen the search
            }
            for (String ref : t.passages()) {
                BibleBooks.Ref r = BibleBooks.parse(ref);
                if (r != null && refLabels.add(r.label())) refs.add(r);
            }
        }
        return new Expansion(matched, List.copyOf(stems), List.copyOf(refs));
    }

    private static boolean matches(String stemmedPhrase, Set<String> queryStems, String queryPhrase) {
        if (stemmedPhrase.isEmpty()) return false;
        if (!stemmedPhrase.contains(" ")) return queryStems.contains(stemmedPhrase);
        return queryPhrase.contains(" " + stemmedPhrase + " ") || queryStems.containsAll(List.of(stemmedPhrase.split(" ")));
    }

    static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
