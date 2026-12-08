package com.churchgeniuspro.care;

import com.churchgeniuspro.hibernate.MemberEngagementSnapshot;
import com.churchgeniuspro.repository.MemberEngagementSnapshotRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The weekly care list (2026-12-08): the people a pastor may want to reach this week.
 *
 * <ul>
 *   <li><b>Missed lately</b> — attended on at least {@link #REGULAR_MIN_DAYS} days in the last 90
 *       and not in the last {@link #MISSED_DAYS}.</li>
 *   <li><b>Guests not yet contacted</b> — first visit in the last {@link #GUEST_DAYS} days and no
 *       follow-up linked to that visitor.</li>
 *   <li><b>Giving changed</b> — gave in the last year and not in the last 90 days, or gave the year
 *       before and not this year. Presence of gifts only; never an amount or a count.</li>
 *   <li><b>This week</b> — birthdays and anniversaries in the next {@link #DATES_DAYS} days.</li>
 * </ul>
 *
 * <p>Rule-based: the same records always give the same list, and nothing is sent to an AI
 * model. Missed and giving read the nightly engagement snapshot (see
 * {@code MemberIntelligenceService}); the other two read live records. Everything is scoped to
 * the church passed in. {@link Access} says which groups the viewer may see — a group that is
 * not allowed is not computed, so its people never leave the database.
 */
@Service
public class CareListService {

    public static final int REGULAR_MIN_DAYS = 3;
    public static final int MISSED_DAYS = 21;
    public static final int GUEST_DAYS = 14;
    public static final int DATES_DAYS = 7;
    public static final int MAX_ROWS = 25;

    /** Which groups the viewer may see, each by the rule of the page that holds that data. */
    public record Access(boolean missed, boolean guests, boolean giving, boolean dates) {
        public boolean any() { return missed || guests || giving || dates; }
        public static Access none() { return new Access(false, false, false, false); }
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);

    private final NamedParameterJdbcTemplate jdbc;
    private final MemberEngagementSnapshotRepository snapshots;

    public CareListService(NamedParameterJdbcTemplate jdbc, MemberEngagementSnapshotRepository snapshots) {
        this.jdbc = jdbc;
        this.snapshots = snapshots;
    }

    static final String LIVE_MEMBERS = "SELECT fm.id, fm.first_name, fm.last_name FROM family_member fm "
            + "JOIN family f ON fm.family_id = f.id AND f.app_client_id = :cid "
            + "WHERE fm.delete_flag = false AND f.delete_flag = false AND COALESCE(fm.inactive, false) = false AND f.inactive = false";

    static final String OPEN_MEMBER_FOLLOW_UPS = "SELECT DISTINCT linked_id FROM follow_up WHERE client_id = :cid AND delete_flag = false "
            + "AND linked_type = 'MEMBER' AND linked_id IS NOT NULL AND status IN ('PENDING', 'MISSED')";

    static final String UNCONTACTED_GUESTS = "SELECT v.id, v.name, v.first_name, v.last_name, v.first_visit_date FROM attendance_visitor v "
            + "WHERE v.client_id = :cid AND v.delete_flag = false AND v.first_visit_date > :since AND v.first_visit_date <= :today "
            + "AND NOT EXISTS (SELECT 1 FROM follow_up fu WHERE fu.client_id = :cid AND fu.delete_flag = false "
            + "AND fu.linked_type = 'VISITOR' AND fu.linked_id = v.id) "
            + "ORDER BY v.first_visit_date DESC, v.id DESC";

    static final String DATED_MEMBERS = "SELECT fm.id, fm.first_name, fm.last_name, fm.birthday_month, fm.birthday_day, "
            + "fm.anniversary_month, fm.anniversary_day FROM family_member fm "
            + "JOIN family f ON fm.family_id = f.id AND f.app_client_id = :cid "
            + "WHERE fm.delete_flag = false AND f.delete_flag = false AND COALESCE(fm.inactive, false) = false AND f.inactive = false "
            + "AND (fm.birthday_month IN (:months) OR fm.anniversary_month IN (:months))";

    private static String church(String clientId) {
        if (clientId == null || clientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
        return clientId;
    }

    private static String name(String first, String last) {
        String n = ((first == null ? "" : first.trim()) + " " + (last == null ? "" : last.trim())).trim();
        return n.isEmpty() ? "(no name)" : n;
    }

    private static Map<String, Object> group(List<Map<String, Object>> rows) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("total", rows.size());
        g.put("items", rows.size() > MAX_ROWS ? new ArrayList<>(rows.subList(0, MAX_ROWS)) : rows);
        return g;
    }

    private static String weeksAgo(LocalDate then, LocalDate today) {
        long days = ChronoUnit.DAYS.between(then, today);
        long weeks = days / 7;
        return weeks <= 1 ? days + " days ago" : weeks + " weeks ago";
    }

    /** The whole list for one viewer. A group the viewer may not see is absent from the answer. */
    @Transactional(readOnly = true)
    public Map<String, Object> list(String clientId, Access access, LocalDate today) {
        String c = church(clientId);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> allowed = new LinkedHashMap<>();
        allowed.put("missed", access.missed());
        allowed.put("guests", access.guests());
        allowed.put("giving", access.giving());
        allowed.put("dates", access.dates());
        out.put("access", allowed);
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("cid", c);

        if (access.missed() || access.giving()) {
            LocalDate day = snapshots.latestDateOnOrBefore(c, today);
            out.put("snapshotDate", day == null ? null : day.toString());
            List<MemberEngagementSnapshot> rows = day == null ? List.of() : snapshots.findByAppClientIdAndSnapshotDate(c, day);
            Map<Integer, String> names = new HashMap<>();
            if (!rows.isEmpty()) {
                jdbc.query(LIVE_MEMBERS, p, rs -> { names.put(rs.getInt(1), name(rs.getString(2), rs.getString(3))); });
            }
            Set<Long> open = new HashSet<>();
            if (!rows.isEmpty()) {
                jdbc.query(OPEN_MEMBER_FOLLOW_UPS, p, rs -> { open.add(rs.getLong(1)); });
            }
            if (access.missed()) out.put("missed", group(missed(rows, names, open, today)));
            if (access.giving()) out.put("giving", group(giving(rows, names, open)));
        }
        if (access.guests()) out.put("guests", group(guests(c, today)));
        if (access.dates()) out.put("dates", group(dates(c, today)));
        return out;
    }

    /** Only the numbers, for the Monday email and the home page. Giving is counted only when allowed. */
    @Transactional(readOnly = true)
    public Map<String, Integer> counts(String clientId, Access access, LocalDate today) {
        Map<String, Object> full = list(clientId, access, today);
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String k : List.of("missed", "guests", "giving", "dates")) {
            Object g = full.get(k);
            if (g instanceof Map<?, ?> m) out.put(k, (Integer) m.get("total"));
        }
        return out;
    }

    static List<Map<String, Object>> missed(List<MemberEngagementSnapshot> rows, Map<Integer, String> names, Set<Long> open, LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MemberEngagementSnapshot s : rows) {
            LocalDate last = s.getLastAttended();
            String n = names.get(s.getMemberId());
            if (n == null || last == null) continue;                               // no longer a live member, or never checked in
            if (s.getAttendance90() < REGULAR_MIN_DAYS) continue;                  // was not attending regularly
            if (!last.isBefore(today.minusDays(MISSED_DAYS - 1))) continue;        // attended within the last three weeks
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("memberId", s.getMemberId());
            m.put("name", n);
            m.put("lastAttended", last.toString());
            m.put("reason", "Last attended " + last.format(DAY) + " (" + weeksAgo(last, today) + "); came "
                    + s.getAttendance90() + " times in the last 90 days.");
            m.put("followUpOpen", open.contains(s.getMemberId().longValue()));
            out.add(m);
        }
        // the longest away first
        out.sort(Comparator.<Map<String, Object>, String>comparing(m -> (String) m.get("lastAttended")));
        return out;
    }

    static List<Map<String, Object>> giving(List<MemberEngagementSnapshot> rows, Map<Integer, String> names, Set<Long> open) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MemberEngagementSnapshot s : rows) {
            String n = names.get(s.getMemberId());
            if (n == null) continue;
            String reason;
            if (s.getGifts365() > 0 && s.getGifts90() == 0) reason = "Gave during the last year; no gift recorded in the last 90 days.";
            else if (s.getGifts365() == 0 && s.getGiftsPrior365() > 0) reason = "Gave the year before; no gift recorded in the last year.";
            else continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("memberId", s.getMemberId());
            m.put("name", n);
            m.put("reason", reason);
            m.put("followUpOpen", open.contains(s.getMemberId().longValue()));
            out.add(m);
        }
        out.sort(Comparator.comparing(m -> ((String) m.get("name")).toLowerCase(Locale.ROOT)));
        return out;
    }

    List<Map<String, Object>> guests(String c, LocalDate today) {
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("cid", c)
                .addValue("today", today).addValue("since", today.minusDays(GUEST_DAYS));
        return jdbc.query(UNCONTACTED_GUESTS, p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("visitorId", rs.getLong("id"));
            String full = rs.getString("name");
            m.put("name", full != null && !full.isBlank() ? full.trim() : name(rs.getString("first_name"), rs.getString("last_name")));
            LocalDate first = rs.getDate("first_visit_date").toLocalDate();
            m.put("firstVisit", first.toString());
            m.put("reason", "First visit " + first.format(DAY) + "; no follow-up yet.");
            m.put("followUpOpen", false);
            return m;
        });
    }

    List<Map<String, Object>> dates(String c, LocalDate today) {
        // month/day of each of the coming days, so a week that crosses a month or the new year is covered
        Map<String, Integer> inDays = new LinkedHashMap<>();
        Set<Integer> months = new HashSet<>();
        for (int i = 0; i <= DATES_DAYS; i++) {
            LocalDate d = today.plusDays(i);
            inDays.putIfAbsent(d.getMonthValue() + "/" + d.getDayOfMonth(), i);
            months.add(d.getMonthValue());
        }
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("cid", c).addValue("months", months);
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query(DATED_MEMBERS, p, rs -> {
            String n = name(rs.getString("first_name"), rs.getString("last_name"));
            int id = rs.getInt("id");
            add(out, inDays, today, id, n, "Birthday", rs.getObject("birthday_month"), rs.getObject("birthday_day"));
            add(out, inDays, today, id, n, "Anniversary", rs.getObject("anniversary_month"), rs.getObject("anniversary_day"));
        });
        out.sort(Comparator.<Map<String, Object>, Integer>comparing(m -> (Integer) m.get("inDays"))
                .thenComparing(m -> ((String) m.get("name")).toLowerCase(Locale.ROOT)));
        return out;
    }

    private static void add(List<Map<String, Object>> out, Map<String, Integer> inDays, LocalDate today, int id, String name,
                            String kind, Object month, Object day) {
        if (!(month instanceof Number mo) || !(day instanceof Number da)) return;
        Integer n = inDays.get(mo.intValue() + "/" + da.intValue());
        if (n == null) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("memberId", id);
        m.put("name", name);
        m.put("kind", kind);
        m.put("inDays", n);
        m.put("date", today.plusDays(n).toString());
        m.put("reason", kind + (n == 0 ? " today" : n == 1 ? " tomorrow" : " on " + today.plusDays(n).format(DAY)) + ".");
        m.put("followUpOpen", false);
        out.add(m);
    }
}
