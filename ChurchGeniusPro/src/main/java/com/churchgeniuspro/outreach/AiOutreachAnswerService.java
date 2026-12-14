package com.churchgeniuspro.outreach;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Genius Assistant answers about Outreach &amp; Missions (2026-12-13): "How many households did
 * the food pantry serve in November?", "How much did we send to missions this year?", "What is
 * low in the pantry?", and "record a distribution" (answered with a link to the page).
 *
 * <p>Read-only. Every figure comes from {@link OutreachService}, which holds counts and amounts
 * only — there is no personal detail of a person helped to reveal. A login without the
 * Outreach &amp; Missions permission is told so and given no figures.
 */
@Service
public class AiOutreachAnswerService {

    private final OutreachService service;

    public AiOutreachAnswerService(OutreachService service) { this.service = service; }

    /** The subject has to be outreach … */
    static final Pattern TOPIC = Pattern.compile("(?i)\\b(outreach|food\\s+pantry|pantry|benevolence|clothing\\s+closet|housing\\s+help|prison\\s+ministry|jail\\s+ministry|"
            + "recovery\\s+ministry|missions?\\s+(?:partners?|support|giving|trips?)|missions|missionar(?:y|ies)|mission\\s+trips?|households?\\s+(?:served|helped)|"
            + "families\\s+(?:served|helped)|distributions?|impact\\s+report)\\b");
    /** … and the sentence has to ask for a figure or a summary. */
    static final Pattern ASK = Pattern.compile("(?i)\\b(how\\s+many|how\\s+much|totals?|summary|summari[sz]e|report|served|helped|given|gave|sent|raised|"
            + "on\\s+hand|in\\s+stock|running\\s+low)\\b");
    static final Pattern DO = Pattern.compile("(?i)^\\s*(?:please\\s+|can you\\s+|could you\\s+|i\\s+(?:want|need|would like)\\s+to\\s+|i'?d like to\\s+|let'?s\\s+|help me\\s+(?:to\\s+)?)?"
            + "(?:record|add|enter|log|create|new|make|set\\s?up|start|open|edit|change|update|delete|remove)\\b");
    static final Pattern MISSIONS = Pattern.compile("(?i)\\b(missions?|missionar(?:y|ies))\\b");
    static final Pattern TRIPS = Pattern.compile("(?i)\\bmission\\s+trips?\\b|\\btrips?\\b");
    static final Pattern STOCK = Pattern.compile("(?i)\\b(on\\s+hand|in\\s+stock|stock|shelf|shelves|running\\s+low|low)\\b");
    /** Never taken from another conversation: these belong to the income / expense / e-mail flows. */
    static final Pattern NOT_OURS = Pattern.compile("(?i)\\b(income|expense|donation|offering|tithe|pledge|e-?mail|meeting|reminder|payroll)\\b");

    public static boolean isOutreachQuestion(String q) {
        if (q == null || q.length() > 400) return false;
        return TOPIC.matcher(q).find() && !NOT_OURS.matcher(q).find() && (ASK.matcher(q).find() || DO.matcher(q).find());
    }

    /** Null = not an outreach question. {@code draftOpen}: another conversation is waiting, so this one stays out of it. */
    public Map<String, Object> handle(HttpServletRequest req, String question, boolean draftOpen, LocalDate today) {
        if (req == null || question == null || draftOpen || !isOutreachQuestion(question)) return null;
        String clientId = OutreachAccess.clientId(req);
        if (clientId == null) {
            Map<String, Object> out = base("outreach.noaccess", "Outreach & Missions is not switched on for your login, so I can't show its figures. "
                    + "Please ask your church administrator to tick Outreach & Missions for you on the Permissions screen.");
            out.put("noAccess", true);
            return out;
        }
        String q = question.trim();
        Map<String, Object> out;
        if (DO.matcher(q).find()) {
            out = base("outreach.link", "Programs, distributions, missions partners, mission trips and pantry stock are entered on the Outreach & Missions page. "
                    + "I can't do that from this chat, so here is the page.");
        } else if (STOCK.matcher(q).find() && q.toLowerCase(Locale.ROOT).contains("pantry")) {
            out = base("outreach.stock", stockAnswer(clientId));
        } else if (TRIPS.matcher(q).find() && q.toLowerCase(Locale.ROOT).contains("trip")) {
            out = base("outreach.trips", tripsAnswer(clientId));
        } else {
            LocalDate[] r = period(q, today);
            out = base("outreach.summary", summaryAnswer(clientId, q, r[0], r[1], today));
        }
        out.put("link", new LinkedHashMap<>(Map.of("label", "Open Outreach & Missions", "url", "/outreach")));
        return out;
    }

    private static Map<String, Object> base(String intent, String answer) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("handled", true); m.put("denied", false); m.put("intent", intent); m.put("answer", answer);
        m.put("kind", "Outreach & Missions"); m.put("source", "AI Search"); m.put("readOnly", true);
        return m;
    }

    // ------------------------------------------------------------------ the period asked about

    private static final Pattern YEAR = Pattern.compile("\\b(20\\d{2})\\b");

    /** "in November", "last month", "this year", "in 2025", "last week" … Default: this year so far. */
    static LocalDate[] period(String q, LocalDate today) {
        String s = q.toLowerCase(Locale.ROOT);
        if (s.contains("last month")) { LocalDate m = today.minusMonths(1); return new LocalDate[] { m.withDayOfMonth(1), m.withDayOfMonth(m.lengthOfMonth()) }; }
        if (s.contains("this month")) return new LocalDate[] { today.withDayOfMonth(1), today };
        if (s.contains("last year")) { int y = today.getYear() - 1; return new LocalDate[] { LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31) }; }
        if (s.contains("last week")) { LocalDate end = today.minusDays(today.getDayOfWeek().getValue() % 7 + 1L); return new LocalDate[] { end.minusDays(6), end }; }
        if (s.contains("this week")) return new LocalDate[] { today.minusDays(today.getDayOfWeek().getValue() % 7L), today };
        if (s.contains("today")) return new LocalDate[] { today, today };
        Matcher ym = YEAR.matcher(s);
        Integer year = ym.find() ? Integer.valueOf(ym.group(1)) : null;
        for (Month m : Month.values()) {
            String full = m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).toLowerCase(Locale.ROOT);
            if (!Pattern.compile("\\b" + full + "\\b|\\b" + full.substring(0, 3) + "\\b\\.?").matcher(s).find()) continue;
            if (m == Month.MAY && !Pattern.compile("\\b(in|for|during|of)\\s+may\\b").matcher(s).find()) continue;   // "may" is also a verb
            int y = year != null ? year : (m.getValue() > today.getMonthValue() ? today.getYear() - 1 : today.getYear());
            LocalDate first = LocalDate.of(y, m, 1);
            return new LocalDate[] { first, first.withDayOfMonth(first.lengthOfMonth()) };
        }
        if (year != null && year >= today.getYear() - 5 && year <= today.getYear()) {
            return new LocalDate[] { LocalDate.of(year, 1, 1), year == today.getYear() ? today : LocalDate.of(year, 12, 31) };
        }
        return new LocalDate[] { today.withDayOfYear(1), today };
    }

    // ------------------------------------------------------------------ the answers

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    private static String money(Object v) {
        BigDecimal b = v instanceof BigDecimal x ? x : BigDecimal.ZERO;
        return NumberFormat.getCurrencyInstance(Locale.US).format(b);
    }

    private static String n(Object v, String one, String many) {
        int i = v instanceof Number x ? x.intValue() : 0;
        return NumberFormat.getIntegerInstance(Locale.US).format(i) + " " + (i == 1 ? one : many);
    }

    @SuppressWarnings("unchecked")
    String summaryAnswer(String clientId, String q, LocalDate from, LocalDate to, LocalDate today) {
        Map<String, Object> impact = service.impact(clientId, from, to, today);
        String span = from.equals(to) ? "On " + DAY.format(from) : "From " + DAY.format(from) + " to " + DAY.format(to);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) impact.get("byProgram");
        String lower = q.toLowerCase(Locale.ROOT);

        // A missions question is about money sent to partners.
        if (MISSIONS.matcher(q).find() && !lower.contains("outreach")) {
            StringBuilder sb = new StringBuilder(span + ", " + money(impact.get("missionsSent")) + " was sent to missions partners");
            List<Map<String, Object>> ps = (List<Map<String, Object>>) impact.get("byPartner");
            if (ps.isEmpty()) return sb.append(". No support payments are recorded for that period.").toString();
            sb.append(": ");
            for (int i = 0; i < Math.min(ps.size(), 6); i++) sb.append(i == 0 ? "" : ", ").append(ps.get(i).get("partner")).append(" ").append(money(ps.get(i).get("sent")));
            if (ps.size() > 6) sb.append(", and ").append(ps.size() - 6).append(" more");
            return sb.append(".").toString();
        }

        // One program named in the question (its own name, or its kind) answers for that program alone.
        Map<String, Object> one = null;
        for (Map<String, Object> r : rows) {
            String name = String.valueOf(r.get("program")).toLowerCase(Locale.ROOT), kind = String.valueOf(r.get("typeLabel")).toLowerCase(Locale.ROOT);
            if (lower.contains(name) || lower.contains(kind)) { one = r; break; }
        }
        Map<String, Object> t = one != null ? one : (Map<String, Object>) impact.get("totals");
        String who = one != null ? String.valueOf(one.get("program")) : "your outreach programs";
        int records = ((Number) t.get("records")).intValue();
        if (records == 0) {
            return span + ", nothing is recorded for " + who + "."
                    + (one == null && rows.isEmpty() ? " Distributions are entered on the Outreach & Missions page." : "");
        }
        StringBuilder sb = new StringBuilder(span + ", " + who + " recorded " + n(t.get("records"), "distribution", "distributions")
                + " serving " + n(t.get("households"), "household", "households"));
        if (((Number) t.get("individuals")).intValue() > 0) sb.append(" (").append(n(t.get("individuals"), "individual", "individuals")).append(")");
        sb.append(", valued at ").append(money(t.get("value")));
        BigDecimal hours = (BigDecimal) t.get("volunteerHours");
        if (hours.signum() > 0) sb.append(", with ").append(hours.stripTrailingZeros().toPlainString()).append(" volunteer hours");
        sb.append(".");
        if (one == null && rows.size() > 1) {
            sb.append(" By program: ");
            for (int i = 0; i < Math.min(rows.size(), 6); i++) {
                Map<String, Object> r = rows.get(i);
                sb.append(i == 0 ? "" : "; ").append(r.get("program")).append(" — ").append(n(r.get("households"), "household", "households")).append(", ").append(money(r.get("value")));
            }
            sb.append(".");
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    String stockAnswer(String clientId) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) service.stock(clientId).get("items");
        List<Map<String, Object>> active = items.stream().filter(i -> Boolean.TRUE.equals(i.get("active"))).toList();
        if (active.isEmpty()) return "No pantry items are set up yet. They are added on the Pantry Stock tab of Outreach & Missions.";
        List<Map<String, Object>> low = active.stream().filter(i -> Boolean.TRUE.equals(i.get("low"))).toList();
        StringBuilder sb = new StringBuilder();
        if (!low.isEmpty()) {
            sb.append(low.size() == 1 ? "One pantry item is running low: " : low.size() + " pantry items are running low: ");
            for (int i = 0; i < Math.min(low.size(), 8); i++) sb.append(i == 0 ? "" : ", ").append(stockLine(low.get(i)));
            sb.append(". ");
        } else {
            sb.append("Nothing on the pantry shelf is running low. ");
        }
        sb.append("On hand: ");
        for (int i = 0; i < Math.min(active.size(), 10); i++) sb.append(i == 0 ? "" : ", ").append(stockLine(active.get(i)));
        if (active.size() > 10) sb.append(", and ").append(active.size() - 10).append(" more");
        return sb.append(".").toString();
    }

    private static String stockLine(Map<String, Object> i) {
        String unit = i.get("unit") == null ? "" : " " + i.get("unit");
        return i.get("name") + " " + ((BigDecimal) i.get("onHand")).stripTrailingZeros().toPlainString() + unit;
    }

    String tripsAnswer(String clientId) {
        List<Map<String, Object>> list = service.trips(clientId);
        if (list.isEmpty()) return "No mission trips are recorded yet. They are added on the Mission Trips tab of Outreach & Missions.";
        StringBuilder sb = new StringBuilder(list.size() == 1 ? "One mission trip is recorded. " : list.size() + " mission trips are recorded. ");
        for (int i = 0; i < Math.min(list.size(), 5); i++) {
            Map<String, Object> t = list.get(i);
            sb.append(t.get("name")).append(": ").append(money(t.get("raised"))).append(" raised");
            if (((BigDecimal) t.get("goal")).signum() > 0) sb.append(" of ").append(money(t.get("goal"))).append(" (").append(t.get("percent")).append("%)");
            sb.append(", ").append(n(((List<?>) t.get("team")).size(), "team member", "team members")).append(". ");
        }
        return sb.toString().trim();
    }
}
