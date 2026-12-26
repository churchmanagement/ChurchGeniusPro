package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.ReportFrequency.Period;
import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.Meeting;
import com.churchgeniuspro.repository.MeetingRepository;
import com.churchgeniuspro.util.MeetingRecurrence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads what happened in a church during a period and turns it into short sentences, one
 * block per section (2026-12-25).
 *
 * <p>Read-only. Every statement carries the church id. Only the sections handed in are
 * read, so a login never causes a query for a page it cannot open. People are counted,
 * not named: donors, children, prayer requests, visitors and follow-ups appear as numbers
 * only. Names appear only for serving teams and preachers; notes only from meetings.
 * A section whose query fails is left out; it never fails the report.
 */
@Service
public class EmailReportBuilder {

    private static final Logger log = LoggerFactory.getLogger(EmailReportBuilder.class);
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US);

    /** Who the report is for. {@code loginId} is the sign-in row id (Pastor's Corner owner), may be null. */
    public record Viewer(String clientId, Integer userId, String username, String role, Long loginId) {
        boolean seesAllFollowUps() { return "SuperAdmin".equals(role) || "Admin".equals(role); }
    }

    /** One section's sentences (plain text; the renderer escapes them). */
    public record Block(ReportSection section, List<String> lines) {}

    /** A built report: only sections with something to say. */
    public record Report(List<Block> blocks) {
        public List<Block> of(Part part) {
            List<Block> out = new ArrayList<>();
            for (Block b : blocks) if (b.section().part() == part) out.add(b);
            return out;
        }
        public boolean isEmpty() { return blocks.isEmpty(); }
    }

    /** Sections whose content is the same for every login of the church (cached per run). */
    private static final Set<ReportSection> PER_VIEWER = Set.of(
            ReportSection.FOLLOW_UPS, ReportSection.SAVED_QUESTIONS, ReportSection.PASTORS_CORNER);

    private final NamedParameterJdbcTemplate jdbc;
    private final MeetingRepository meetings;

    public EmailReportBuilder(NamedParameterJdbcTemplate jdbc, MeetingRepository meetings) {
        this.jdbc = jdbc;
        this.meetings = meetings;
    }

    /**
     * @param cache shared by one overnight run, so logins of the same church do not repeat
     *              the same queries; pass a fresh map for a single report
     */
    public Report build(Viewer v, Collection<ReportSection> sections, Period p, LocalDate today, Map<String, List<String>> cache) {
        List<Block> out = new ArrayList<>();
        for (ReportSection s : ReportSection.values()) {
            if (!sections.contains(s)) continue;
            List<String> lines;
            if (PER_VIEWER.contains(s)) {
                lines = read(s, v, p, today);
            } else {
                String key = v.clientId() + "|" + s + "|" + p.from() + "|" + p.to();
                lines = cache.get(key);
                if (lines == null) { lines = read(s, v, p, today); cache.put(key, lines); }
            }
            if (!lines.isEmpty()) out.add(new Block(s, lines));
        }
        return new Report(out);
    }

    private List<String> read(ReportSection s, Viewer v, Period p, LocalDate today) {
        List<String> out = new ArrayList<>();
        try {
            MapSqlParameterSource q = new MapSqlParameterSource()
                    .addValue("cid", v.clientId())
                    .addValue("f", p.from()).addValue("t", p.to())
                    .addValue("fts", Timestamp.valueOf(p.from().atStartOfDay()))
                    .addValue("tts", Timestamp.valueOf(p.to().atStartOfDay()))
                    .addValue("today", today).addValue("user", v.username()).addValue("login", v.loginId());
            switch (s) {
                case FAMILIES:        families(out, q); break;
                case MEMBERSHIP:      membership(out, q); break;
                case GROUPS:          groups(out, q); break;
                case UNSUBSCRIBED:    unsubscribed(out, q); break;
                case PRIVATE_ACCESS:  privateAccess(out, q); break;
                case AI_ACTIVITY:     aiActivity(out, q); break;
                case MEETINGS:        meetings(out, v, p, q); break;
                case ATTENDANCE:      attendance(out, q); break;
                case EVENTS:          events(out, p, q); break;
                case KIDS:            kids(out, q); break;
                case SUNDAY_SCHOOL:   sundaySchool(out, q); break;
                case WORSHIP:         worship(out, q); break;
                case PRAYER:          prayer(out, q); break;
                case OUTREACH:        outreach(out, q); break;
                case FOLLOW_UPS:      followUps(out, v, q); break;
                case VOLUNTEERS:      volunteers(out, q); break;
                case SAVED_LISTS:     savedLists(out, q); break;
                case AUTOMATIONS:     automations(out, q); break;
                case SAVED_QUESTIONS: savedQuestions(out, q); break;
                case PASTORS_CORNER:  pastorsCorner(out, v, q); break;
                case INCOME:          income(out, q); break;
                case EXPENSE:         expense(out, q); break;
                case PLEDGES:         pledges(out, q); break;
                case PAYROLL:         payroll(out, q); break;
                case GIVERS:          givers(out, q); break;
                case OUTREACH_SPENDING: outreachSpending(out, q); break;
                case MINISTRY_REPORT: ministryReport(out, p, q); break;
                default: break;
            }
        } catch (RuntimeException e) {
            log.warn("Email report: section {} left out for client {} ({})", s, v.clientId(), e.getClass().getSimpleName());
            return List.of();
        }
        return out;
    }

    // ── administrative ──────────────────────────────────────────────────────

    private void families(List<String> out, MapSqlParameterSource q) {
        long fam = n("SELECT COUNT(*) FROM family WHERE app_client_id = :cid AND delete_flag = false AND created_date >= :fts AND created_date < :tts", q);
        long ppl = n("SELECT COUNT(*) FROM family_member WHERE app_client_id = :cid AND delete_flag = false AND created_date >= :fts AND created_date < :tts", q);
        if (fam > 0 && ppl > 0) out.add(c(fam, "new family", "new families") + " and " + c(ppl, "person", "people") + " were added.");
        else if (fam > 0) out.add(c(fam, "new family was", "new families were") + " added.");
        else if (ppl > 0) out.add(c(ppl, "person was", "people were") + " added to the directory.");
    }

    private void membership(List<String> out, MapSqlParameterSource q) {
        long in = n("SELECT COUNT(*) FROM membership_family WHERE app_client_id = :cid AND delete_flag = false AND created_date >= :fts AND created_date < :tts", q);
        if (in > 0) out.add(c(in, "membership request", "membership requests") + " came in.");
    }

    private void groups(List<String> out, MapSqlParameterSource q) {
        long g = n("SELECT COUNT(*) FROM app_group WHERE app_client_id = :cid AND delete_flag = false AND created_date >= :fts AND created_date < :tts", q);
        long m = n("SELECT COUNT(*) FROM group_member gm JOIN app_group g ON g.id = gm.group_id AND g.app_client_id = :cid AND g.delete_flag = false "
                 + "WHERE gm.app_client_id = :cid AND gm.delete_flag = false AND gm.created_date >= :fts AND gm.created_date < :tts", q);
        if (g > 0) out.add(c(g, "new group was", "new groups were") + " created.");
        if (m > 0) out.add(c(m, "person was", "people were") + " added to groups.");
    }

    private void unsubscribed(List<String> out, MapSqlParameterSource q) {
        long u = n("SELECT COUNT(*) FROM email_unsubscribe WHERE client_id = :cid AND unsubscribed_at >= :fts AND unsubscribed_at < :tts", q);
        if (u > 0) out.add(c(u, "person", "people") + " unsubscribed from church emails.");
    }

    private void privateAccess(List<String> out, MapSqlParameterSource q) {
        long blocked = n("SELECT COUNT(*) FROM private_access_log WHERE client_id = :cid AND status = 'BLOCKED' AND created_at >= :fts AND created_at < :tts", q);
        if (blocked > 0) out.add(c(blocked, "attempt", "attempts") + " to open a private page from outside the allowed network "
                + (blocked == 1 ? "was" : "were") + " blocked.");
    }

    private void aiActivity(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, COUNT(DISTINCT actor) AS people FROM ai_audit_log "
                + "WHERE client_id = :cid AND channel <> 'CONSENT' AND created_at >= :fts AND created_at < :tts", q);
        long total = num(r.get("n")), people = num(r.get("people"));
        if (total > 0) out.add("AI features were used " + c(total, "time", "times") + " by " + c(people, "person", "people") + ".");
    }

    private void meetings(List<String> out, Viewer v, Period p, MapSqlParameterSource q) {
        Set<String> skipped = new HashSet<>();
        jdbc.query("SELECT meeting_id, skip_date FROM meeting_skip_date WHERE app_client_id = :cid AND skip_date >= :f AND skip_date < :t", q,
                rs -> { skipped.add(rs.getInt(1) + "|" + rs.getDate(2).toLocalDate()); });
        Map<String, Integer> byType = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(p.from(), p.to());
        for (Meeting m : meetings.findByAppClientIdAndDeleteFlagFalse(v.clientId())) {
            int held = 0;
            for (LocalDate d : MeetingRecurrence.listOccurrences(m, p.from(), 400, days - 1)) {
                if (d.isBefore(p.to()) && !skipped.contains(m.getId() + "|" + d)) held++;
            }
            if (held == 0) continue;
            String name = m.getMeetingType() == null || m.getMeetingType().getTypeName() == null ? "Meeting" : m.getMeetingType().getTypeName().trim();
            byType.merge(name, held, Integer::sum);
            if (p.singleDay() && notes.size() < 3) {
                String note = plain(m.getNote(), 200);
                if (!note.isEmpty()) notes.add(name + ": " + note);
            }
        }
        if (byType.isEmpty()) return;
        if (p.singleDay()) {
            out.add(join(new ArrayList<>(byType.keySet()), 6) + (byType.size() == 1 ? " was" : " were") + " on the calendar.");
            out.addAll(notes);
        } else {
            int total = byType.values().stream().mapToInt(Integer::intValue).sum();
            List<String> parts = new ArrayList<>();
            byType.forEach((k, n) -> parts.add(k + " (" + n + ")"));
            out.add(c(total, "meeting was", "meetings were") + " on the calendar: " + join(parts, 6) + ".");
        }
    }

    private void attendance(List<String> out, MapSqlParameterSource q) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT COALESCE(NULLIF(TRIM(service_type), ''), 'Attendance') AS svc, COUNT(*) AS n, "
              + "SUM(CASE WHEN person_type = 'VISITOR' THEN 1 ELSE 0 END) AS visitors "
              + "FROM attendance_record WHERE client_id = :cid AND delete_flag = false AND status IN ('PRESENT', 'LATE') "
              + "AND attendance_date >= :f AND attendance_date < :t GROUP BY 1 ORDER BY 2 DESC", q);
        long total = 0, visitors = 0;
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            total += num(r.get("n")); visitors += num(r.get("visitors"));
            if (parts.size() < 5) parts.add(r.get("svc") + " (" + num(r.get("n")) + ")");
        }
        if (total == 0) return;
        out.add(c(total, "check-in was", "check-ins were") + " recorded: " + join(parts, 5) + ".");
        if (visitors > 0) out.add(c(visitors, "of them was a visitor", "of them were visitors") + ".");
    }

    private void events(List<String> out, Period p, MapSqlParameterSource q) {
        List<Map<String, Object>> held = jdbc.queryForList(
                "SELECT e.event_name AS name, (SELECT COUNT(*) FROM event_registration r WHERE r.event_id = e.id AND r.client_id = :cid) AS regs "
              + "FROM church_event e WHERE e.app_client_id = :cid AND e.delete_flag = false AND e.event_date >= :f AND e.event_date < :t ORDER BY e.event_date", q);
        for (int i = 0; i < held.size() && i < 5; i++) {
            long regs = num(held.get(i).get("regs"));
            out.add(plain(String.valueOf(held.get(i).get("name")), 120) + " took place" + (regs > 0 ? " with " + c(regs, "registration", "registrations") : "") + ".");
        }
        if (held.size() > 5) out.add("And " + c(held.size() - 5, "more event", "more events") + ".");
        long regs = n("SELECT COUNT(*) FROM event_registration r JOIN church_event e ON e.id = r.event_id AND e.app_client_id = :cid AND e.delete_flag = false "
                    + "WHERE r.client_id = :cid AND r.created_date >= :fts AND r.created_date < :tts AND e.event_date >= :t", q);
        if (regs > 0) out.add(c(regs, "new registration", "new registrations") + " came in for upcoming events.");
    }

    private void kids(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, COUNT(DISTINCT child_id) AS kids FROM km_checkin "
                + "WHERE client_id = :cid AND checkin_time >= :fts AND checkin_time < :tts", q);
        long nn = num(r.get("n")), kids = num(r.get("kids"));
        if (nn > 0) out.add(c(kids, "child was", "children were") + " checked in to Kids Ministry" + (nn > kids ? " (" + nn + " check-ins)" : "") + ".");
    }

    private void sundaySchool(List<String> out, MapSqlParameterSource q) {
        List<String> titles = jdbc.queryForList("SELECT DISTINCT lesson_title FROM ss_lesson WHERE client_id = :cid AND delete_flag = false "
                + "AND lesson_date >= :f AND lesson_date < :t AND lesson_title IS NOT NULL ORDER BY lesson_title", q, String.class);
        if (titles.isEmpty()) return;
        List<String> clean = new ArrayList<>();
        for (String t : titles) { String s = plain(t, 80); if (!s.isEmpty()) clean.add(s); }
        if (!clean.isEmpty()) out.add(c(clean.size(), "Sunday School lesson was", "Sunday School lessons were") + " taught: " + join(clean, 4) + ".");
    }

    private void worship(List<String> out, MapSqlParameterSource q) {
        Map<String, List<String>> teams = new LinkedHashMap<>();
        jdbc.query("SELECT a.assignment_date, g.group_name, m.member_name FROM worship_assignment a "
                 + "JOIN worship_group g ON g.id = a.group_id AND g.client_id = :cid "
                 + "LEFT JOIN worship_assignment_member m ON m.assignment_id = a.id AND m.client_id = :cid "
                 + "WHERE a.client_id = :cid AND a.delete_flag = false AND a.skipped = false AND a.assignment_date >= :f AND a.assignment_date < :t "
                 + "ORDER BY a.assignment_date, g.group_name, m.sort_order", q, rs -> {
            String key = rs.getDate(1).toLocalDate().format(SHORT) + ", " + plain(rs.getString(2), 60);
            List<String> names = teams.computeIfAbsent(key, k -> new ArrayList<>());
            String name = plain(rs.getString(3), 60);
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        });
        int shown = 0;
        for (Map.Entry<String, List<String>> e : teams.entrySet()) {
            if (shown++ == 6) { out.add("And " + c(teams.size() - 6, "more worship team", "more worship teams") + "."); break; }
            out.add(e.getKey() + (e.getValue().isEmpty() ? " served." : " served: " + join(e.getValue(), 10) + "."));
        }
    }

    private void prayer(List<String> out, MapSqlParameterSource q) {
        long a = n("SELECT COUNT(*) FROM public_prayer_request WHERE client_id = :cid AND delete_flag = false AND created_at >= :fts AND created_at < :tts", q);
        long b = n("SELECT COUNT(*) FROM prayer_request WHERE client_id = :cid AND delete_flag = false AND created_at >= :fts AND created_at < :tts", q);
        if (a + b > 0) out.add(c(a + b, "new prayer request was", "new prayer requests were") + " received.");
    }

    private void outreach(List<String> out, MapSqlParameterSource q) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.name AS name, COUNT(*) AS n, COALESCE(SUM(d.households), 0) AS households, COALESCE(SUM(d.individuals), 0) AS individuals "
              + "FROM outreach_distribution d JOIN outreach_program p ON p.id = d.program_id AND p.app_client_id = :cid "
              + "WHERE d.app_client_id = :cid AND d.given_on >= :f AND d.given_on < :t GROUP BY p.name ORDER BY 2 DESC", q);
        for (int i = 0; i < rows.size() && i < 5; i++) {
            Map<String, Object> r = rows.get(i);
            long h = num(r.get("households")), ind = num(r.get("individuals"));
            String reach = h > 0 && ind > 0 ? ", reaching " + c(h, "household", "households") + " and " + c(ind, "person", "people")
                         : h > 0 ? ", reaching " + c(h, "household", "households") : ind > 0 ? ", reaching " + c(ind, "person", "people") : "";
            out.add(plain(String.valueOf(r.get("name")), 80) + ": " + c(num(r.get("n")), "distribution", "distributions") + reach + ".");
        }
        long trips = n("SELECT COUNT(*) FROM mission_trip WHERE app_client_id = :cid AND start_date >= :f AND start_date < :t", q);
        if (trips > 0) out.add(c(trips, "mission trip", "mission trips") + " set out.");
    }

    private void followUps(List<String> out, Viewer v, MapSqlParameterSource q) {
        String mine = v.seesAllFollowUps() ? "" : " AND LOWER(assigned_to) = LOWER(:user)";
        String base = " FROM follow_up WHERE client_id = :cid AND (delete_flag IS NULL OR delete_flag = false)" + mine;
        long created = n("SELECT COUNT(*)" + base + " AND created_at >= :fts AND created_at < :tts", q);
        long done = n("SELECT COUNT(*)" + base + " AND status = 'COMPLETED' AND updated_at >= :fts AND updated_at < :tts", q);
        long overdue = n("SELECT COUNT(*)" + base + " AND status IN ('PENDING', 'MISSED') AND due_date < :today", q);
        String whose = v.seesAllFollowUps() ? "" : " assigned to you";
        if (created > 0) out.add(c(created, "follow-up" + whose + " was", "follow-ups" + whose + " were") + " created.");
        if (done > 0) out.add(c(done, "follow-up" + whose + " was", "follow-ups" + whose + " were") + " completed.");
        if (overdue > 0 && (created > 0 || done > 0)) out.add(c(overdue, "open follow-up" + whose + " is", "open follow-ups" + whose + " are") + " past the due date.");
    }

    private void volunteers(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, "
                + "SUM(CASE WHEN LOWER(assignment_status) = 'confirmed' THEN 1 ELSE 0 END) AS yes, "
                + "SUM(CASE WHEN LOWER(assignment_status) = 'declined' THEN 1 ELSE 0 END) AS no "
                + "FROM volunteer_assignment WHERE app_client_id = :cid AND delete_flag = false AND event_date >= :f AND event_date < :t", q);
        long total = num(r.get("n")), yes = num(r.get("yes")), no = num(r.get("no"));
        if (total == 0) return;
        out.add(c(total, "volunteer assignment was", "volunteer assignments were") + " scheduled: " + yes + " confirmed"
                + (no > 0 ? ", " + no + " declined" : "") + ".");
    }

    private void savedLists(List<String> out, MapSqlParameterSource q) {
        List<String> run = jdbc.queryForList("SELECT name FROM ai_saved_people_list WHERE app_client_id = :cid AND delete_flag = false "
                + "AND last_run_at >= :fts AND last_run_at < :tts ORDER BY last_run_at DESC", q, String.class);
        long made = n("SELECT COUNT(*) FROM ai_saved_people_list WHERE app_client_id = :cid AND delete_flag = false AND created_at >= :fts AND created_at < :tts", q);
        if (made > 0) out.add(c(made, "new saved list was", "new saved lists were") + " created.");
        if (!run.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (String s : run) names.add(plain(s, 60));
            out.add((run.size() == 1 ? "This saved list was last run in this period: " : "These saved lists were last run in this period: ") + join(names, 5) + ".");
        }
    }

    private void automations(List<String> out, MapSqlParameterSource q) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT d.name AS name, COUNT(*) AS n FROM workflow_run r JOIN workflow_definition d ON d.id = r.definition_id AND d.app_client_id = :cid "
              + "WHERE r.app_client_id = :cid AND r.status = 'DONE' AND r.created_at >= :fts AND r.created_at < :tts GROUP BY d.name ORDER BY 2 DESC", q);
        for (int i = 0; i < rows.size() && i < 5; i++) {
            out.add("The \u201c" + plain(String.valueOf(rows.get(i).get("name")), 80) + "\u201d automation ran " + c(num(rows.get(i).get("n")), "time", "times") + ".");
        }
        long failed = n("SELECT COUNT(*) FROM workflow_run WHERE app_client_id = :cid AND status IN ('FAILED', 'DENIED') AND created_at >= :fts AND created_at < :tts", q);
        if (failed > 0) out.add(c(failed, "automation run", "automation runs") + " did not finish. Open Automations to see why.");
    }

    private void savedQuestions(List<String> out, MapSqlParameterSource q) {
        long nn = n("SELECT COUNT(*) FROM ai_saved_question WHERE app_client_id = :cid AND owner_key = :user AND created_at >= :fts AND created_at < :tts", q);
        if (nn > 0) out.add("You saved " + c(nn, "new question", "new questions") + " in Genius Assistant.");
    }

    private void pastorsCorner(List<String> out, Viewer v, MapSqlParameterSource q) {
        if (v.loginId() == null) return;      // sermons are private to the login that wrote them
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT title, preacher_name, preach_date FROM pc_sermon "
                + "WHERE app_client_id = :cid AND owner_login_id = :login AND deleted_at IS NULL AND preach_date >= :f AND preach_date < :t ORDER BY preach_date", q);
        for (int i = 0; i < rows.size() && i < 6; i++) {
            Map<String, Object> r = rows.get(i);
            String who = plain(r.get("preacher_name") == null ? "" : r.get("preacher_name").toString(), 60);
            out.add("Your sermon \u201c" + plain(String.valueOf(r.get("title")), 100) + "\u201d was planned for "
                    + ((java.sql.Date) r.get("preach_date")).toLocalDate().format(SHORT) + (who.isEmpty() ? "" : " (" + who + ")") + ".");
        }
    }

    /** Monthly and yearly reports only: a pointer to the page, when the month had any attendance or giving. */
    private void ministryReport(List<String> out, Period p, MapSqlParameterSource q) {
        if (java.time.temporal.ChronoUnit.DAYS.between(p.from(), p.to()) < 28) return;
        long any = n("SELECT (SELECT COUNT(*) FROM attendance_record WHERE client_id = :cid AND delete_flag = false AND attendance_date >= :f AND attendance_date < :t) "
                   + "+ (SELECT COUNT(*) FROM income WHERE app_client_id = :cid AND delete_flag = false AND income_date >= :f AND income_date < :t)", q);
        if (any > 0) out.add("The Ministry Report for " + p.label() + " is ready. Open More → Ministry Report to read or print it.");
    }

    /** A meeting on the calendar for one day: its category, start time (null when none is stored) and street address ("" when none). */
    public record DayMeeting(String name, LocalTime start, String place) {}

    /**
     * The church's meetings that occur on one day, for the weather note in a report's opening
     * (2026-12-26). Read-only; skipped dates are left out. Only what is stored is returned:
     * the app does not record whether a meeting is online, so nothing here says so.
     */
    public List<DayMeeting> meetingsOn(String clientId, LocalDate day) {
        List<DayMeeting> out = new ArrayList<>();
        try {
            MapSqlParameterSource q = new MapSqlParameterSource().addValue("cid", clientId).addValue("d", java.sql.Date.valueOf(day));
            Set<Integer> skipped = new HashSet<>();
            jdbc.query("SELECT meeting_id FROM meeting_skip_date WHERE app_client_id = :cid AND skip_date = :d", q, rs -> { skipped.add(rs.getInt(1)); });
            for (Meeting m : meetings.findByAppClientIdAndDeleteFlagFalse(clientId)) {
                if (skipped.contains(m.getId()) || MeetingRecurrence.listOccurrences(m, day, 5, 0).stream().noneMatch(day::equals)) continue;
                String name = m.getMeetingType() == null || m.getMeetingType().getTypeName() == null ? "A meeting" : m.getMeetingType().getTypeName().trim();
                out.add(new DayMeeting(plain(name, 60), clock(m.getStartTime()), plain(m.getAddress1(), 60)));
                if (out.size() >= 20) break;
            }
        } catch (RuntimeException e) {
            log.warn("Email report: today's meetings left out for client {} ({})", clientId, e.getClass().getSimpleName());
            return List.of();
        }
        return out;
    }

    /** "18:30" as a time, or null. */
    static LocalTime clock(String hhmm) {
        if (hhmm == null || hhmm.isBlank()) return null;
        try {
            String[] p = hhmm.trim().split(":");
            return LocalTime.of(Integer.parseInt(p[0].trim()), p.length > 1 ? Integer.parseInt(p[1].trim()) : 0);
        } catch (RuntimeException e) { return null; }
    }

    // ── the week ahead ──────────────────────────────────────────────────────

    /**
     * What is on the calendar for the seven days starting {@code today}, for the sections handed
     * in. Counts and titles only; the same privacy rules as the rest of the report.
     */
    public List<String> ahead(Viewer v, Collection<ReportSection> sections, LocalDate today, Map<String, List<String>> cache) {
        List<String> out = new ArrayList<>();
        Period p = new Period(today, today.plusDays(7), "");
        MapSqlParameterSource q = new MapSqlParameterSource().addValue("cid", v.clientId()).addValue("f", p.from()).addValue("t", p.to())
                .addValue("fts", Timestamp.valueOf(p.from().atStartOfDay())).addValue("tts", Timestamp.valueOf(p.to().atStartOfDay()))
                .addValue("user", v.username()).addValue("login", v.loginId());
        for (ReportSection s : List.of(ReportSection.MEETINGS, ReportSection.EVENTS, ReportSection.WORSHIP, ReportSection.VOLUNTEERS,
                ReportSection.FOLLOW_UPS, ReportSection.PASTORS_CORNER)) {
            if (!sections.contains(s)) continue;
            boolean own = PER_VIEWER.contains(s);
            String key = v.clientId() + "|ahead|" + s + "|" + today;
            List<String> lines = own ? null : cache.get(key);
            if (lines == null) {
                lines = new ArrayList<>();
                try { aheadFor(s, lines, v, p, q); }
                catch (RuntimeException e) {
                    log.warn("Email report: week ahead for {} left out for client {} ({})", s, v.clientId(), e.getClass().getSimpleName());
                    lines = new ArrayList<>();
                }
                if (!own) cache.put(key, lines);
            }
            out.addAll(lines);
        }
        return out;
    }

    private void aheadFor(ReportSection s, List<String> out, Viewer v, Period p, MapSqlParameterSource q) {
        switch (s) {
            case MEETINGS: {
                List<String> past = new ArrayList<>();
                meetings(past, v, p, q);
                if (!past.isEmpty()) out.add(past.get(0).replace(" were on the calendar", " are on the calendar").replace(" was on the calendar", " is on the calendar"));
                break;
            }
            case EVENTS: {
                List<Map<String, Object>> rows = jdbc.queryForList("SELECT event_name, event_date FROM church_event WHERE app_client_id = :cid AND delete_flag = false "
                        + "AND event_date >= :f AND event_date < :t ORDER BY event_date", q);
                List<String> names = new ArrayList<>();
                for (Map<String, Object> r : rows) names.add(plain(String.valueOf(r.get("event_name")), 80) + " (" + ((java.sql.Date) r.get("event_date")).toLocalDate().format(SHORT) + ")");
                if (!names.isEmpty()) out.add("Coming up: " + join(names, 5) + ".");
                break;
            }
            case WORSHIP: {
                List<String> past = new ArrayList<>();
                worship(past, q);
                for (String line : past) out.add(line.replace(" served: ", " will serve: ").replace(" served.", " will serve."));
                break;
            }
            case VOLUNTEERS: {
                long total = n("SELECT COUNT(*) FROM volunteer_assignment WHERE app_client_id = :cid AND delete_flag = false "
                        + "AND LOWER(COALESCE(assignment_status, '')) <> 'declined' AND event_date >= :f AND event_date < :t", q);
                if (total > 0) out.add(c(total, "volunteer assignment is", "volunteer assignments are") + " scheduled.");
                break;
            }
            case FOLLOW_UPS: {
                String mine = v.seesAllFollowUps() ? "" : " AND LOWER(assigned_to) = LOWER(:user)";
                long due = n("SELECT COUNT(*) FROM follow_up WHERE client_id = :cid AND (delete_flag IS NULL OR delete_flag = false)" + mine
                        + " AND status IN ('PENDING', 'MISSED') AND due_date >= :fts AND due_date < :tts", q);
                if (due > 0) out.add(c(due, "follow-up" + (v.seesAllFollowUps() ? "" : " assigned to you") + " is", "follow-ups" + (v.seesAllFollowUps() ? "" : " assigned to you") + " are") + " due.");
                break;
            }
            case PASTORS_CORNER: {
                List<String> past = new ArrayList<>();
                pastorsCorner(past, v, q);
                for (String line : past) out.add(line.replace(" was planned for ", " is planned for "));
                break;
            }
            default: break;
        }
    }

    // ── sections the church has not used yet ────────────────────────────────

    private static final Map<ReportSection, String> USED = new LinkedHashMap<>();
    static {
        USED.put(ReportSection.GROUPS,        "SELECT 1 FROM app_group WHERE app_client_id = :cid");
        USED.put(ReportSection.MEETINGS,      "SELECT 1 FROM meeting WHERE app_client_id = :cid");
        USED.put(ReportSection.ATTENDANCE,    "SELECT 1 FROM attendance_record WHERE client_id = :cid");
        USED.put(ReportSection.EVENTS,        "SELECT 1 FROM church_event WHERE app_client_id = :cid");
        USED.put(ReportSection.KIDS,          "SELECT 1 FROM km_checkin WHERE client_id = :cid");
        USED.put(ReportSection.SUNDAY_SCHOOL, "SELECT 1 FROM ss_lesson WHERE client_id = :cid");
        USED.put(ReportSection.WORSHIP,       "SELECT 1 FROM worship_assignment WHERE client_id = :cid");
        USED.put(ReportSection.PRAYER,        "SELECT 1 FROM prayer_request WHERE client_id = :cid UNION ALL SELECT 1 FROM public_prayer_request WHERE client_id = :cid");
        USED.put(ReportSection.OUTREACH,      "SELECT 1 FROM outreach_program WHERE app_client_id = :cid");
        USED.put(ReportSection.FOLLOW_UPS,    "SELECT 1 FROM follow_up WHERE client_id = :cid");
        USED.put(ReportSection.VOLUNTEERS,    "SELECT 1 FROM volunteer_assignment WHERE app_client_id = :cid");
        USED.put(ReportSection.SAVED_LISTS,   "SELECT 1 FROM ai_saved_people_list WHERE app_client_id = :cid");
        USED.put(ReportSection.AUTOMATIONS,   "SELECT 1 FROM workflow_definition WHERE app_client_id = :cid");
        USED.put(ReportSection.INCOME,        "SELECT 1 FROM income WHERE app_client_id = :cid");
        USED.put(ReportSection.EXPENSE,       "SELECT 1 FROM expense WHERE app_client_id = :cid");
        USED.put(ReportSection.PLEDGES,       "SELECT 1 FROM pledge_member WHERE client_id = :cid");
        USED.put(ReportSection.PAYROLL,       "SELECT 1 FROM payroll_run WHERE app_client_id = :cid");
    }

    /**
     * Of the sections this login may open, those the church has never put anything in (deleted
     * rows count as used). A check that fails counts as used, so a tip is never shown by mistake.
     */
    public List<ReportSection> neverUsed(Viewer v, Collection<ReportSection> sections, Map<String, List<String>> cache) {
        List<ReportSection> out = new ArrayList<>();
        MapSqlParameterSource q = new MapSqlParameterSource("cid", v.clientId());
        for (Map.Entry<ReportSection, String> e : USED.entrySet()) {
            if (!sections.contains(e.getKey())) continue;
            String key = v.clientId() + "|used|" + e.getKey();
            List<String> used = cache.get(key);
            if (used == null) {
                try { used = jdbc.queryForList("SELECT 1 FROM (" + e.getValue() + ") x LIMIT 1", q, Integer.class).isEmpty() ? List.of() : List.of("y"); }
                catch (RuntimeException ex) { used = List.of("y"); }
                cache.put(key, used);
            }
            if (used.isEmpty()) out.add(e.getKey());
        }
        return out;
    }

    // ── accounting ──────────────────────────────────────────────────────────

    private void income(List<String> out, MapSqlParameterSource q) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.source_name AS name, COUNT(*) AS n, COALESCE(SUM(i.amount), 0) AS total FROM income i "
              + "LEFT JOIN sub_source s ON s.id = i.sub_source_id WHERE i.app_client_id = :cid AND i.delete_flag = false "
              + "AND i.income_date >= :f AND i.income_date < :t GROUP BY s.source_name ORDER BY 3 DESC", q);
        ledger(out, rows, "Income", "entry", "entries");
    }

    private void expense(List<String> out, MapSqlParameterSource q) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT pu.purpose_name AS name, COUNT(*) AS n, COALESCE(SUM(e.amount), 0) AS total FROM expense e "
              + "LEFT JOIN purpose pu ON pu.id = e.purpose_id WHERE e.app_client_id = :cid AND e.delete_flag = false "
              + "AND e.expense_date >= :f AND e.expense_date < :t GROUP BY pu.purpose_name ORDER BY 3 DESC", q);
        ledger(out, rows, "Expenses", "entry", "entries");
    }

    private void ledger(List<String> out, List<Map<String, Object>> rows, String what, String one, String many) {
        BigDecimal total = BigDecimal.ZERO; long count = 0;
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            BigDecimal t = dec(r.get("total"));
            total = total.add(t); count += num(r.get("n"));
            if (parts.size() < 5) parts.add(plain(r.get("name") == null ? "Other" : r.get("name").toString(), 60) + " " + money(t));
        }
        if (count == 0) return;
        out.add(what + ": " + money(total) + " in " + c(count, one, many) + ".");
        if (rows.size() > 1) out.add("Largest: " + join(parts, 5) + ".");
    }

    private void pledges(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, COALESCE(SUM(pledge_amount), 0) AS total FROM pledge_member "
                + "WHERE client_id = :cid AND delete_flag = false AND created_date >= :fts AND created_date < :tts", q);
        long nn = num(r.get("n"));
        if (nn > 0) out.add(c(nn, "new pledge was", "new pledges were") + " made, " + money(dec(r.get("total"))) + " in all.");
    }

    private void payroll(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) AS n, COALESCE(SUM(total_net), 0) AS net, COALESCE(SUM(employee_count), 0) AS people FROM payroll_run "
                + "WHERE app_client_id = :cid AND status IN ('APPROVED', 'PAID') AND pay_date >= :f AND pay_date < :t", q);
        long nn = num(r.get("n"));
        if (nn > 0) out.add(c(nn, "payroll run", "payroll runs") + " had a pay date in this period: " + money(dec(r.get("net"))) + " net for "
                + c(num(r.get("people")), "pay stub", "pay stubs") + ".");
    }

    private void givers(List<String> out, MapSqlParameterSource q) {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(DISTINCT member_id) AS members, SUM(CASE WHEN member_id IS NULL THEN 1 ELSE 0 END) AS guests FROM income "
                + "WHERE app_client_id = :cid AND delete_flag = false AND income_date >= :f AND income_date < :t", q);
        long members = num(r.get("members")), guests = num(r.get("guests"));
        if (members > 0) out.add(c(members, "member", "members") + " gave" + (guests > 0 ? ", and " + c(guests, "gift", "gifts") + " came from guests or loose offering" : "") + ".");
    }

    private void outreachSpending(List<String> out, MapSqlParameterSource q) {
        BigDecimal support = dec(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM missions_support WHERE app_client_id = :cid AND sent_on >= :f AND sent_on < :t", q, BigDecimal.class));
        BigDecimal given = dec(jdbc.queryForObject("SELECT COALESCE(SUM(amount_value), 0) FROM outreach_distribution WHERE app_client_id = :cid AND given_on >= :f AND given_on < :t", q, BigDecimal.class));
        if (support.signum() > 0) out.add("Missions support sent: " + money(support) + ".");
        if (given.signum() > 0) out.add("Value given through outreach programs: " + money(given) + ".");
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private long n(String sql, MapSqlParameterSource q) {
        Long v = jdbc.queryForObject(sql, q, Long.class);
        return v == null ? 0 : v;
    }

    private static long num(Object o) { return o instanceof Number x ? x.longValue() : 0; }

    private static BigDecimal dec(Object o) {
        if (o instanceof BigDecimal b) return b;
        return o instanceof Number x ? BigDecimal.valueOf(x.doubleValue()) : BigDecimal.ZERO;
    }

    static String money(BigDecimal v) { return NumberFormat.getCurrencyInstance(Locale.US).format(v); }

    /** "1 person" / "3 people" — the noun phrase is chosen by the number. */
    static String c(long n, String one, String many) { return String.format(Locale.US, "%,d", n) + " " + (n == 1 ? one : many); }

    static String join(List<String> items, int max) {
        List<String> shown = items.size() > max ? items.subList(0, max) : items;
        String s = String.join(", ", shown);
        return items.size() > max ? s + " and " + (items.size() - max) + " more" : s;
    }

    /** Text only: tags and control characters removed, spaces collapsed, cut at {@code max}. */
    static String plain(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&")
                    .replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").replaceAll(" ([.,;:!?])", "$1").trim();
        return t.length() > max ? t.substring(0, max - 1).trim() + "\u2026" : t;
    }
}
