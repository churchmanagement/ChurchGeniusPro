package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.SermonHtmlSanitizer;
import com.churchgeniuspro.service.OpenAiVoiceService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Pastor's Corner AI assistant (Phases C and G). Every result is a DRAFT the pastor reviews and
 * chooses to insert — nothing here writes to a sermon.
 *
 * <p>Bible safety: the model is told to cite passages by reference only and never to quote verse
 * text. Every reference it returns is parsed and checked against the bundled public-domain Bible;
 * references that do not exist are removed and reported, references written inside the draft text
 * that cannot be checked are marked "(reference not verified)", and verse text is shown only from
 * the database. Drafts carry the label {@link #LABEL}.
 *
 * <p>Privacy: the model sees only what the pastor typed or selected and — when a sermon id is given
 * — the sermon as this viewer may read it (another login's private notes are never included). No
 * member, giving or contact data is sent.
 */
@Service
public class SermonAiService {

    public static final String LABEL = "AI suggestion — review before using. Not Bible text; verse text comes only from the public-domain Bible (KJV, WEB, ASV).";
    static final int MAX_INPUT = 8000;
    static final int MAX_CONTEXT = 6000;

    /** action → [label, instruction]. 21 sermon actions + 5 Phase G resources. */
    public static final LinkedHashMap<String, String[]> ACTIONS = new LinkedHashMap<>();
    static {
        a("outline", "Outline", "Write a sermon outline (introduction, 3 main points with sub-points, conclusion) for the topic or passage.");
        a("points", "Main points", "Suggest three to five clear main points for this sermon.");
        a("introduction", "Introduction", "Write an engaging sermon introduction (about 150–250 words).");
        a("conclusion", "Conclusion", "Write a sermon conclusion with a clear call to response (about 150–250 words).");
        a("illustration", "Illustration ideas", "Suggest three short, original illustrations (true-to-life scenarios, not invented quotes or statistics) that fit the point.");
        a("application", "Applications", "Suggest practical, specific life applications for the congregation.");
        a("explain", "Explain the passage", "Explain the background, context and meaning of the passage in plain language. Mention cultural and literary context.");
        a("crossrefs", "Related passages", "Suggest related Bible passages (references only) and say in one sentence how each connects.");
        a("expand", "Expand", "Expand the selected text into a fuller paragraph, keeping the pastor's voice and meaning.");
        a("shorten", "Shorten", "Shorten the selected text while keeping its meaning.");
        a("rewrite", "Rewrite for clarity", "Rewrite the selected text so it is clearer and easier to follow aloud.");
        a("warmer", "Warmer tone", "Rewrite the selected text in a warmer, more pastoral tone.");
        a("transitions", "Transitions", "Suggest smooth spoken transitions between the sermon's sections.");
        a("titles", "Title ideas", "Suggest eight sermon title ideas.");
        a("discussion", "Discussion questions", "Write six small-group discussion questions based on this sermon.");
        a("prayer", "Closing prayer", "Write a short closing prayer that fits this sermon.");
        a("summary", "Bulletin summary", "Write a 60–90 word summary of the sermon for the church bulletin.");
        // Phase 11 (2026-12-07): the sermon as content for the week
        a("social", "Social posts", "Write three short social media posts (each under 60 words) for the church's Facebook or Instagram page, based on this sermon. Each post gives one idea from the sermon in plain, warm language and ends with the main Bible reference (reference only, no verse text). No invented quotes, statistics or stories; no hashtags beyond two per post.");
        a("newsletter", "Newsletter recap", "Write a 150–200 word recap of this sermon for the church's email newsletter: what the passage is, the main idea, the key points in order, and one thing to do this week. Write it for people who were not there. Give Bible references only, no verse text.");
        a("children", "Children's version", "Retell the main idea for children aged 6–10 in simple words, with one activity idea.");
        a("review", "Review my draft", "Read the draft and list, factually and kindly, places that may be unclear, claims that need a source, and passages that may need more explanation. Do not grade or score.");
        // Phase G resources
        a("series-plan", "Plan a series", "Plan a sermon series: a series title, then 4–8 weeks, each with a title, main passage and one-sentence focus.");
        a("bible-study", "Bible study guide", "Write a Bible study guide: background, observation questions, interpretation questions and application questions.");
        a("youth-lesson", "Youth lesson", "Write a youth (ages 12–18) lesson: hook, teaching, discussion questions and a challenge for the week.");
        a("children-lesson", "Children's lesson", "Write a children's (ages 6–10) lesson: opening activity, Bible story retold simply, memory verse reference, craft or game idea.");
        a("seasonal", "Seasonal / special occasion", "Suggest a sermon plan for the season or occasion named (e.g. Easter, Christmas, Mother's Day, a funeral, a wedding).");
    }

    private static void a(String key, String label, String instruction) { ACTIONS.put(key, new String[]{label, instruction}); }

    static final String SYSTEM = "You help a Christian pastor prepare sermons. Write in clear English for a church congregation. "
            + "RULES: (1) Never quote Bible verse text — refer to passages by reference only (e.g. John 3:16), and only real references. "
            + "(2) Never invent quotations, statistics, sources or personal stories presented as true; offer illustrations as clearly hypothetical. "
            + "(3) Never mention or guess anyone's age, personal details or private information. (4) Respect the pastor's theology; when interpretations differ, say so briefly. "
            + "Reply as JSON: {\"text\": \"the draft, plain text with blank lines between paragraphs and '- ' for list items\", "
            + "\"references\": [{\"ref\": \"Book chapter:verse\", \"why\": \"one short reason\"}]}.";

    private static final Pattern INLINE_REF = Pattern.compile(
            "\\b((?:[1-3]\\s?)?[A-Z][a-z]+(?:\\s(?:of\\s)?[A-Z][a-z]+)?)\\s(\\d{1,3})(?::(\\d{1,3})(?:[-–](\\d{1,3}))?)?\\b");

    private final OpenAiVoiceService openAi;
    private final BibleService bible;
    private final SermonService sermons;

    public SermonAiService(OpenAiVoiceService openAi, BibleService bible, SermonService sermons) {
        this.openAi = openAi;
        this.bible = bible;
        this.sermons = sermons;
    }

    public boolean enabled() { return openAi.isEnabled(); }

    public static List<Map<String, Object>> actionList() {
        List<Map<String, Object>> out = new ArrayList<>();
        ACTIONS.forEach((k, v) -> out.add(Map.of("key", k, "label", v[0], "resource", Set.of("series-plan", "bible-study", "youth-lesson", "children-lesson", "seasonal").contains(k))));
        return out;
    }

    private void requireEnabled() {
        if (!enabled()) throw new PastorException(503, "AI_OFF", "The AI assistant is not available right now. Your sermon is unaffected.");
    }

    /** Runs one action and returns a reviewed draft (never saved). */
    public Map<String, Object> run(PastorViewer v, String action, Long sermonId, String input, String selection, String extra) {
        String[] def = ACTIONS.get(action == null ? "" : action.trim());
        if (def == null) throw PastorException.bad("Unknown AI action.");
        String in = clip(input, MAX_INPUT), sel = clip(selection, MAX_INPUT), ex = clip(extra, 500);
        String ctx = sermonId == null ? "" : context(v, sermonId);
        if (in.isEmpty() && sel.isEmpty() && ctx.isEmpty()) throw PastorException.bad("Type a topic or passage, select some text, or open a sermon first.");
        if (Set.of("expand", "shorten", "rewrite", "warmer").contains(action) && sel.isEmpty() && in.isEmpty())
            throw PastorException.bad("Select the text you want me to work on.");
        requireEnabled();
        StringBuilder user = new StringBuilder("TASK: ").append(def[1]).append('\n');
        if (!ex.isEmpty()) user.append("PASTOR'S NOTE: ").append(ex).append('\n');
        if (!in.isEmpty()) user.append("TOPIC / PASSAGE / REQUEST: ").append(in).append('\n');
        if (!sel.isEmpty()) user.append("SELECTED TEXT:\n").append(sel).append('\n');
        if (!ctx.isEmpty()) user.append("CURRENT SERMON (for context):\n").append(ctx).append('\n');
        double temp = Set.of("shorten", "rewrite", "review", "explain").contains(action) ? 0.3 : 0.7;
        JsonNode r = openAi.chatJson(SYSTEM, user.toString(), temp);
        if (r == null) throw new PastorException(502, "AI_FAILED", "The AI assistant did not answer. Please try again.");
        Map<String, Object> out = draft(r.path("text").asText(""), r.path("references"));
        out.put("action", action);
        out.put("actionLabel", def[0]);
        return out;
    }

    /**
     * "Prepare My Sunday Sermon": a complete proposal (title, main passage, sections) the pastor
     * reviews; the page creates a NEW sermon from it only if they choose to.
     */
    public Map<String, Object> prepareSunday(PastorViewer v, String passageOrTopic, Integer minutes, String audience, String notes) {
        String q = clip(passageOrTopic, 300);
        if (q.isEmpty()) throw PastorException.bad("Type the passage or topic for Sunday.");
        int mins = minutes == null ? 30 : Math.max(5, Math.min(90, minutes));
        requireEnabled();
        String sys = SYSTEM.replace("Reply as JSON: {\"text\"", "Reply as JSON: {\"title\": \"sermon title\", \"subject\": \"one-line theme\", "
                + "\"mainRef\": \"main passage reference\", \"sections\": [{\"kind\": \"INTRODUCTION|POINT|SUBPOINT|ILLUSTRATION|EXPLANATION|APPLICATION|CONCLUSION|PRAYER|DISCUSSION\", "
                + "\"title\": \"heading\", \"text\": \"content\"}], \"text\"");
        String user = "TASK: Prepare a complete sermon draft of about " + mins + " minutes for Sunday on: " + q
                + (audience == null || audience.isBlank() ? "" : "\nAUDIENCE: " + clip(audience, 200))
                + (notes == null || notes.isBlank() ? "" : "\nPASTOR'S NOTES: " + clip(notes, 2000))
                + "\nInclude an introduction, three main points (each with explanation, an illustration idea and an application), a conclusion and a closing prayer. "
                + "Put a short overview in \"text\".";
        JsonNode r = openAi.chatJson(sys, user, 0.7);
        if (r == null) throw new PastorException(502, "AI_FAILED", "The AI assistant did not answer. Please try again.");
        Map<String, Object> out = draft(r.path("text").asText(""), r.path("references"));
        out.put("title", clip(r.path("title").asText(""), 300));
        out.put("subject", clip(r.path("subject").asText(""), 300));
        BibleBooks.Ref main = BibleBooks.parse(r.path("mainRef").asText(""));
        Boolean mainOk = main == null ? Boolean.FALSE : bible.verify(main);
        out.put("mainRef", main != null && !Boolean.FALSE.equals(mainOk) ? main.label() : "");
        List<Map<String, Object>> secs = new ArrayList<>();
        Set<String> kinds = Set.of("INTRODUCTION", "POINT", "SUBPOINT", "ILLUSTRATION", "EXPLANATION", "APPLICATION", "CONCLUSION", "PRAYER", "DISCUSSION");
        int unverified = 0;
        for (JsonNode s : r.path("sections")) {
            if (secs.size() >= 30) break;
            String kind = s.path("kind").asText("POINT").toUpperCase(Locale.ROOT);
            if (!kinds.contains(kind)) kind = "POINT";
            Marked m = markInline(clip(s.path("text").asText(""), 6000));
            unverified += m.unverified;
            secs.add(Map.of("kind", kind, "title", clip(s.path("title").asText(""), 300), "html", toHtml(m.text)));
        }
        if (secs.isEmpty()) throw new PastorException(502, "AI_FAILED", "The AI assistant did not return a usable draft. Please try again.");
        out.put("sections", secs);
        out.put("unverifiedInline", ((Integer) out.get("unverifiedInline")) + unverified);
        return out;
    }

    /** A short conversation about the sermon (≤ 20 turns). */
    public Map<String, Object> chat(PastorViewer v, List<Map<String, Object>> messages, Long sermonId) {
        if (messages == null || messages.isEmpty()) throw PastorException.bad("Type a message.");
        List<Map<String, Object>> last = messages.size() > 20 ? messages.subList(messages.size() - 20, messages.size()) : messages;
        StringBuilder conv = new StringBuilder();
        for (Map<String, Object> m : last) {
            String role = "assistant".equals(String.valueOf(m.get("role"))) ? "ASSISTANT" : "PASTOR";
            conv.append(role).append(": ").append(clip(String.valueOf(m.get("content")), 3000)).append('\n');
        }
        if (conv.length() > 20000) conv.delete(0, conv.length() - 20000);
        String ctx = sermonId == null ? "" : context(v, sermonId);
        requireEnabled();
        String user = (ctx.isEmpty() ? "" : "CURRENT SERMON (for context):\n" + ctx + "\n\n") + "CONVERSATION:\n" + conv
                + "\nReply to the pastor's last message.";
        JsonNode r = openAi.chatJson(SYSTEM, user, 0.6);
        if (r == null) throw new PastorException(502, "AI_FAILED", "The AI assistant did not answer. Please try again.");
        return draft(r.path("text").asText(""), r.path("references"));
    }

    /** Organises a spoken transcript into a sermon outline draft (Voice-to-Sermon). */
    public Map<String, Object> organizeTranscript(PastorViewer v, String transcript) {
        String t = clip(transcript, 20000);
        if (t.isEmpty()) throw PastorException.bad("There is no transcript to organise.");
        requireEnabled();
        JsonNode r = openAi.chatJson(SYSTEM, "TASK: The pastor dictated these sermon thoughts aloud. Organise them into a clear sermon outline, "
                + "keeping the pastor's own words and ideas; do not add new theology.\nTRANSCRIPT:\n" + t, 0.3);
        if (r == null) throw new PastorException(502, "AI_FAILED", "The AI assistant did not answer. Please try again.");
        return draft(r.path("text").asText(""), r.path("references"));
    }

    /* ── verification ─────────────────────────────────────────────────────── */

    record Marked(String text, int unverified) {}

    /** Builds the reviewed draft: sanitised HTML, verified references with database text, removed references. */
    Map<String, Object> draft(String text, JsonNode refs) {
        Marked m = markInline(clip(text, 20000));
        List<Map<String, Object>> ok = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (refs != null) {
            for (JsonNode n : refs) {
                if (ok.size() + removed.size() >= 25) break;
                String raw = n.isTextual() ? n.asText() : n.path("ref").asText("");
                BibleBooks.Ref ref = BibleBooks.parse(raw);
                Boolean exists = ref == null ? Boolean.FALSE : bible.verify(ref);
                if (ref == null || Boolean.FALSE.equals(exists)) { if (!raw.isBlank()) removed.add(clip(raw, 80)); continue; }
                if (!seen.add(ref.label())) continue;
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("ref", ref.label());
                x.put("why", clip(n.path("why").asText(""), 300));
                x.put("verified", exists != null);
                x.put("text", exists == null || ref.verseFrom() == null ? "" : bible.text(ref, "KJV"));
                x.put("translation", "KJV");
                ok.add(x);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("html", toHtml(m.text));
        out.put("text", m.text);
        out.put("references", ok);
        out.put("removedReferences", removed);
        out.put("unverifiedInline", m.unverified);
        out.put("label", LABEL);
        out.put("draft", true);
        return out;
    }

    /** Marks references written inside the draft that do not exist in the Bible. */
    Marked markInline(String text) {
        Matcher mt = INLINE_REF.matcher(text);
        StringBuilder sb = new StringBuilder();
        int unverified = 0;
        while (mt.find()) {
            String whole = mt.group();
            String bookPart = mt.group(1);
            String replacement = whole;
            String refText = whole;
            if (BibleBooks.bookNo(bookPart) == 0 && bookPart.contains(" ")) {
                String tail = bookPart.substring(bookPart.indexOf(' ') + 1);      // "In John" → "John"
                if (BibleBooks.bookNo(tail) > 0) { bookPart = tail; refText = whole.substring(whole.indexOf(tail)); }
            }
            if (BibleBooks.bookNo(bookPart) > 0) {
                BibleBooks.Ref r = BibleBooks.parse(refText);
                Boolean ok = r == null ? Boolean.FALSE : bible.verify(r);
                if (Boolean.FALSE.equals(ok)) { replacement = whole + " (reference not verified)"; unverified++; }
            }
            mt.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        mt.appendTail(sb);
        return new Marked(sb.toString(), unverified);
    }

    /** Plain draft text → safe HTML (paragraphs and bullet lists). */
    static String toHtml(String text) {
        StringBuilder h = new StringBuilder();
        boolean inList = false;
        for (String block : text.replace("\r", "").split("\n")) {
            String line = block.trim();
            if (line.isEmpty()) { if (inList) { h.append("</ul>"); inList = false; } continue; }
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ")) {
                if (!inList) { h.append("<ul>"); inList = true; }
                h.append("<li>").append(esc(line.substring(2).trim())).append("</li>");
            } else {
                if (inList) { h.append("</ul>"); inList = false; }
                if (line.startsWith("#")) h.append("<h3>").append(esc(line.replaceFirst("^#+\\s*", ""))).append("</h3>");
                else h.append("<p>").append(esc(line)).append("</p>");
            }
        }
        if (inList) h.append("</ul>");
        return SermonHtmlSanitizer.sanitize(h.toString());
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                .replaceAll("\\*\\*(.+?)\\*\\*", "<strong>$1</strong>");
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    /** The sermon as this viewer may read it, as plain text (other logins' notes never included). */
    @SuppressWarnings("unchecked")
    String context(PastorViewer v, long sermonId) {
        Map<String, Object> doc = sermons.get(v, sermonId);
        Map<String, Object> s = (Map<String, Object>) doc.get("sermon");
        StringBuilder b = new StringBuilder();
        b.append("Title: ").append(s.get("title")).append('\n');
        if (s.get("subject") != null) b.append("Theme: ").append(s.get("subject")).append('\n');
        if (s.get("mainRef") != null) b.append("Main passage: ").append(s.get("mainRef")).append('\n');
        for (Map<String, Object> sec : (List<Map<String, Object>>) doc.get("sections")) {
            if ("NOTES".equals(sec.get("kind"))) continue;
            b.append('[').append(sec.get("kind")).append("] ").append(sec.get("title") == null ? "" : sec.get("title")).append(": ")
                    .append(SermonHtmlSanitizer.plainText(String.valueOf(sec.get("html")))).append('\n');
            if (b.length() > MAX_CONTEXT) break;
        }
        return clip(b.toString(), MAX_CONTEXT);
    }
}
