package com.churchgeniuspro.volunteer;

import com.churchgeniuspro.hibernate.VolunteerAssignment;
import com.churchgeniuspro.hibernate.VolunteerBlockout;
import com.churchgeniuspro.repository.VolunteerAssignmentRepository;
import com.churchgeniuspro.repository.VolunteerBlockoutRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Volunteer auto-scheduling (2026-12-08): who to ask for a date, and who to ask instead when
 * someone declines.
 *
 * <p><b>Who can be suggested for a role on a date</b>: a volunteer whose profile is Active and
 * lists the role, who is a live member of this church, and who on that date is not already
 * serving (any role), has not declined, and is not marked unavailable. A role marked "requires a
 * background check" also needs a cleared check that is still current on that date.
 *
 * <p><b>Order (fairness)</b>: fewest times served in the {@value #LOOKBACK_DAYS} days before the
 * date, then longest since last serving (never served first), then name. One person is
 * suggested for at most one role per date.
 *
 * <p>Suggestions write nothing. {@link #apply} and {@link #replace} create ordinary
 * {@code pending} assignments, exactly as the Assignments form does — nobody is notified
 * here; the admin sends notifications with the existing button. Every query is scoped to
 * the church passed in.
 */
@Service
public class VolunteerSchedulingService {

    public static final int LOOKBACK_DAYS = 56;
    public static final int MAX_PER_ROLE = 20;
    public static final int ALTERNATES = 5;
    public static final int MAX_BLOCKOUT_DAYS = 366;

    /** How many people a role needs. */
    public record Need(long roleId, int count) {}

    /** A volunteer who could serve, with the figures the order is based on. */
    public record Candidate(int memberId, String name, int servedRecently, LocalDate lastServed) {
        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("memberId", memberId); m.put("name", name); m.put("servedRecently", servedRecently);
            m.put("lastServed", lastServed == null ? null : lastServed.toString());
            return m;
        }
    }

    public static class SchedulingException extends RuntimeException {
        public SchedulingException(String message) { super(message); }
    }

    /** Qualified, active, live — before the per-date exclusions. Named parameters: cid, role, date, since. */
    static final String CANDIDATES =
            "SELECT fm.id AS member_id, fm.first_name, fm.last_name, "
          + " (SELECT COUNT(*) FROM volunteer_assignment a WHERE a.app_client_id = :cid AND a.family_member_id = fm.id AND a.delete_flag = false "
          + "   AND LOWER(COALESCE(a.assignment_status, 'pending')) <> 'declined' AND a.event_date >= :since AND a.event_date < :date) AS served, "
          + " (SELECT MAX(a.event_date) FROM volunteer_assignment a WHERE a.app_client_id = :cid AND a.family_member_id = fm.id AND a.delete_flag = false "
          + "   AND LOWER(COALESCE(a.assignment_status, 'pending')) <> 'declined' AND a.event_date < :date) AS last_served "
          + "FROM volunteer_profile vp "
          + "JOIN volunteer_profile_role vpr ON vpr.volunteer_profile_id = vp.id AND vpr.app_client_id = :cid AND vpr.delete_flag = false AND vpr.role_id = :role "
          + "JOIN family_member fm ON fm.id = vp.family_member_id AND fm.delete_flag = false AND COALESCE(fm.inactive, false) = false "
          + "JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid AND f.delete_flag = false "
          + "WHERE vp.app_client_id = :cid AND vp.delete_flag = false AND LOWER(COALESCE(vp.status, 'active')) = 'active' "
          // not already asked for that date (serving or declined: either way, do not ask again)
          + "AND NOT EXISTS (SELECT 1 FROM volunteer_assignment a WHERE a.app_client_id = :cid AND a.family_member_id = fm.id AND a.delete_flag = false AND a.event_date = :date) "
          + "AND NOT EXISTS (SELECT 1 FROM volunteer_blockout b WHERE b.app_client_id = :cid AND b.family_member_id = fm.id AND b.delete_flag = false "
          + "   AND b.start_date <= :date AND b.end_date >= :date) "
          // a role that requires a background check takes only people whose check is cleared and still current on that date (2026-12-08)
          + "AND (COALESCE((SELECT r.requires_background_check FROM volunteer_role r WHERE r.id = :role AND r.app_client_id = :cid), false) = false "
          + "  OR EXISTS (SELECT 1 FROM volunteer_background_check c WHERE c.app_client_id = :cid AND c.family_member_id = fm.id AND c.status = 'CLEARED' "
          + "     AND (c.expiry_date IS NULL OR c.expiry_date >= :date)))";

    static final String ROLE = "SELECT role_name, max_capacity FROM volunteer_role WHERE id = :role AND app_client_id = :cid AND delete_flag = false";

    static final String FILLED = "SELECT COUNT(*) FROM volunteer_assignment a WHERE a.app_client_id = :cid AND a.delete_flag = false AND a.role_id = :role "
          + "AND a.event_date = :date AND LOWER(COALESCE(a.assignment_status, 'pending')) <> 'declined'";

    /** Declined, still ahead, and nobody has been put in their place yet. Named parameters: cid, today. */
    static final String NEEDS_REPLACEMENT =
            "SELECT a.id, a.event_id, a.event_label, a.event_date, a.shift_time, a.role_id, a.family_member_id, a.responded_at, "
          + " r.role_name, fm.first_name, fm.last_name "
          + "FROM volunteer_assignment a "
          + "LEFT JOIN volunteer_role r ON r.id = a.role_id AND r.app_client_id = :cid "
          + "LEFT JOIN family_member fm ON fm.id = a.family_member_id "
          + "WHERE a.app_client_id = :cid AND a.delete_flag = false AND LOWER(a.assignment_status) = 'declined' "
          + "AND a.event_date IS NOT NULL AND a.event_date >= :today AND a.role_id IS NOT NULL "
          + "AND NOT EXISTS (SELECT 1 FROM volunteer_assignment n WHERE n.app_client_id = :cid AND n.delete_flag = false AND n.replaces_assignment_id = a.id) "
          + "ORDER BY a.event_date ASC, a.id ASC";

    static final Comparator<Candidate> FAIR = Comparator
            .comparingInt(Candidate::servedRecently)
            .thenComparing(Candidate::lastServed, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(c -> c.name().toLowerCase(Locale.ROOT))
            .thenComparingInt(Candidate::memberId);

    private final NamedParameterJdbcTemplate jdbc;
    private final VolunteerAssignmentRepository assignments;
    private final VolunteerBlockoutRepository blockouts;

    public VolunteerSchedulingService(NamedParameterJdbcTemplate jdbc, VolunteerAssignmentRepository assignments, VolunteerBlockoutRepository blockouts) {
        this.jdbc = jdbc;
        this.assignments = assignments;
        this.blockouts = blockouts;
    }

    private static String church(String clientId) {
        if (clientId == null || clientId.isBlank()) throw new SchedulingException("Please sign in.");
        return clientId;
    }

    private static String name(String first, String last) {
        String n = ((first == null ? "" : first.trim()) + " " + (last == null ? "" : last.trim())).trim();
        return n.isEmpty() ? "(no name)" : n;
    }

    /** Everyone who could fill the role on the date, in fair order. */
    @Transactional(readOnly = true)
    public List<Candidate> candidates(String clientId, long roleId, LocalDate date) {
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("cid", church(clientId)).addValue("role", roleId)
                .addValue("date", date).addValue("since", date.minusDays(LOOKBACK_DAYS));
        List<Candidate> out = new ArrayList<>(jdbc.query(CANDIDATES, p, (rs, i) -> new Candidate(rs.getInt("member_id"),
                name(rs.getString("first_name"), rs.getString("last_name")), rs.getInt("served"),
                rs.getDate("last_served") == null ? null : rs.getDate("last_served").toLocalDate())));
        out.sort(FAIR);
        return out;
    }

    private Map<String, Object> role(String clientId, long roleId) {
        List<Map<String, Object>> r = jdbc.queryForList(ROLE, new MapSqlParameterSource().addValue("cid", clientId).addValue("role", roleId));
        if (r.isEmpty()) throw new SchedulingException("That role was not found.");
        return r.get(0);
    }

    private int filled(String clientId, long roleId, LocalDate date) {
        Integer n = jdbc.queryForObject(FILLED, new MapSqlParameterSource().addValue("cid", clientId).addValue("role", roleId).addValue("date", date), Integer.class);
        return n == null ? 0 : n;
    }

    /**
     * A proposed schedule for one date. Writes nothing. For each role: who is suggested, who
     * could stand in instead, how many are already serving, and how many places stay empty
     * because nobody else is available.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> suggest(String clientId, LocalDate date, List<Need> needs, LocalDate today) {
        String cid = church(clientId);
        if (date == null) throw new SchedulingException("Choose a date.");
        if (date.isBefore(today)) throw new SchedulingException("Choose today or a later date.");
        if (needs == null || needs.isEmpty()) throw new SchedulingException("Choose at least one role.");
        Set<Integer> used = new HashSet<>();
        Set<Long> seenRoles = new HashSet<>();
        List<Map<String, Object>> roles = new ArrayList<>();
        for (Need need : needs) {
            if (!seenRoles.add(need.roleId())) continue;
            if (need.count() < 1 || need.count() > MAX_PER_ROLE) throw new SchedulingException("Ask for between 1 and " + MAX_PER_ROLE + " people per role.");
            Map<String, Object> role = role(cid, need.roleId());
            int already = filled(cid, need.roleId(), date);
            Integer cap = role.get("max_capacity") == null ? null : ((Number) role.get("max_capacity")).intValue();
            int wanted = cap == null ? need.count() : Math.max(0, Math.min(need.count(), cap - already));
            List<Map<String, Object>> picks = new ArrayList<>(), alternates = new ArrayList<>();
            for (Candidate c : candidates(cid, need.roleId(), date)) {
                if (used.contains(c.memberId())) continue;
                if (picks.size() < wanted) { picks.add(c.view()); used.add(c.memberId()); }
                else if (alternates.size() < ALTERNATES) alternates.add(c.view());
                else break;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roleId", need.roleId());
            m.put("roleName", role.get("role_name"));
            m.put("asked", need.count());
            m.put("alreadyServing", already);
            m.put("capacity", cap);
            m.put("suggested", picks);
            m.put("alternates", alternates);
            m.put("unfilled", Math.max(0, wanted - picks.size()));
            m.put("overCapacity", cap != null && need.count() > Math.max(0, cap - already));
            roles.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("lookbackDays", LOOKBACK_DAYS);
        out.put("roles", roles);
        return out;
    }

    /** One chosen person for one role. */
    public record Pick(long roleId, int memberId) {}

    /**
     * Saves a reviewed schedule as ordinary pending assignments. Each pick is checked again
     * (still qualified, still free, role still has room); a pick that no longer passes is
     * skipped and reported, never forced.
     */
    @Transactional
    public Map<String, Object> apply(String clientId, LocalDate date, Integer eventId, String eventLabel, String shiftTime, List<Pick> picks, LocalDate today) {
        String cid = church(clientId);
        if (date == null || date.isBefore(today)) throw new SchedulingException("Choose today or a later date.");
        if (picks == null || picks.isEmpty()) throw new SchedulingException("Nobody was chosen.");
        if (picks.size() > 200) throw new SchedulingException("Too many people in one schedule.");
        List<Long> created = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        Set<Integer> done = new HashSet<>();
        for (Pick pick : picks) {
            Map<String, Object> role = role(cid, pick.roleId());
            Candidate c = candidates(cid, pick.roleId(), date).stream().filter(x -> x.memberId() == pick.memberId()).findFirst().orElse(null);
            Integer cap = role.get("max_capacity") == null ? null : ((Number) role.get("max_capacity")).intValue();
            String why = c == null ? "is no longer available for that role on that date"
                    : !done.add(pick.memberId()) ? "was chosen twice"
                    : cap != null && filled(cid, pick.roleId(), date) >= cap ? "was left out because the role is full" : null;
            if (why != null) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("memberId", pick.memberId()); s.put("roleId", pick.roleId()); s.put("reason", (c == null ? "This person" : c.name()) + " " + why + ".");
                skipped.add(s);
                continue;
            }
            created.add(save(cid, date, eventId, eventLabel, shiftTime, pick.roleId(), pick.memberId(), null).getId());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created.size());
        out.put("assignmentIds", created);
        out.put("skipped", skipped);
        return out;
    }

    private VolunteerAssignment save(String cid, LocalDate date, Integer eventId, String eventLabel, String shiftTime, long roleId, int memberId, Long replaces) {
        VolunteerAssignment a = new VolunteerAssignment();
        a.setAppClientId(cid);
        a.setEventDate(date);
        a.setEventId(eventId);
        a.setEventLabel(eventLabel == null || eventLabel.isBlank() ? null : (eventLabel.length() > 300 ? eventLabel.substring(0, 300) : eventLabel.trim()));
        a.setShiftTime(shiftTime == null || shiftTime.isBlank() ? null : (shiftTime.length() > 100 ? shiftTime.substring(0, 100) : shiftTime.trim()));
        a.setRoleId(roleId);
        a.setFamilyMemberId(memberId);
        a.setAssignmentStatus("pending");
        a.setCreatedAt(LocalDateTime.now());
        a.setReplacesAssignmentId(replaces);
        return assignments.saveAndFlush(a);          // flushed so the next pick's checks see it
    }

    /** Declined assignments still ahead with nobody in their place, each with who could step in. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> needsReplacement(String clientId, LocalDate today) {
        String cid = church(clientId);
        List<Map<String, Object>> rows = jdbc.queryForList(NEEDS_REPLACEMENT, new MapSqlParameterSource().addValue("cid", cid).addValue("today", today));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            LocalDate date = ((java.sql.Date) r.get("event_date")).toLocalDate();
            long roleId = ((Number) r.get("role_id")).longValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("assignmentId", ((Number) r.get("id")).longValue());
            m.put("eventDate", date.toString());
            m.put("eventLabel", r.get("event_label"));
            m.put("shiftTime", r.get("shift_time"));
            m.put("roleId", roleId);
            m.put("roleName", r.get("role_name") == null ? "" : r.get("role_name"));
            m.put("declinedBy", name((String) r.get("first_name"), (String) r.get("last_name")));
            m.put("candidates", candidates(cid, roleId, date).stream().limit(ALTERNATES).map(Candidate::view).toList());
            out.add(m);
        }
        return out;
    }

    /**
     * Puts someone in a declined volunteer's place: a new pending assignment for the same date,
     * event and role. {@code memberId} null takes the first person in fair order.
     */
    @Transactional
    public Map<String, Object> replace(String clientId, long declinedAssignmentId, Integer memberId, LocalDate today) {
        String cid = church(clientId);
        VolunteerAssignment old = assignments.findByIdAndAppClientId(declinedAssignmentId, cid).orElse(null);
        if (old == null || old.isDeleteFlag()) throw new SchedulingException("That assignment was not found.");
        if (!"declined".equalsIgnoreCase(old.getAssignmentStatus())) throw new SchedulingException("Only a declined assignment can be replaced.");
        if (old.getEventDate() == null || old.getEventDate().isBefore(today)) throw new SchedulingException("That date has passed.");
        if (old.getRoleId() == null) throw new SchedulingException("That assignment has no role to fill.");
        Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM volunteer_assignment n WHERE n.app_client_id = :cid AND n.delete_flag = false AND n.replaces_assignment_id = :id",
                new MapSqlParameterSource().addValue("cid", cid).addValue("id", declinedAssignmentId), Integer.class);
        if (already != null && already > 0) throw new SchedulingException("Someone has already been put in that place.");
        List<Candidate> list = candidates(cid, old.getRoleId(), old.getEventDate());
        Candidate c = memberId == null ? (list.isEmpty() ? null : list.get(0))
                : list.stream().filter(x -> x.memberId() == memberId).findFirst().orElse(null);
        if (c == null) throw new SchedulingException(memberId == null ? "Nobody else is available for that role on that date." : "That person is not available for that role on that date.");
        VolunteerAssignment a = save(cid, old.getEventDate(), old.getEventId(), old.getEventLabel(), old.getShiftTime(), old.getRoleId(), c.memberId(), old.getId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assignmentId", a.getId());
        out.put("memberId", c.memberId());
        out.put("name", c.name());
        return out;
    }

    // ---------------------------------------------------------------- unavailable dates

    @Transactional
    public VolunteerBlockout addBlockout(String clientId, int memberId, LocalDate from, LocalDate to, String note, String by, LocalDate today) {
        String cid = church(clientId);
        if (from == null) throw new SchedulingException("Choose a start date.");
        LocalDate end = to == null ? from : to;
        if (end.isBefore(from)) throw new SchedulingException("The end date is before the start date.");
        if (end.isBefore(today)) throw new SchedulingException("Those dates have passed.");
        if (java.time.temporal.ChronoUnit.DAYS.between(from, end) + 1 > MAX_BLOCKOUT_DAYS) throw new SchedulingException("Choose a year or less.");
        Integer live = jdbc.queryForObject("SELECT COUNT(*) FROM family_member fm JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid "
                + "WHERE fm.id = :mid AND fm.delete_flag = false AND f.delete_flag = false", new MapSqlParameterSource().addValue("cid", cid).addValue("mid", memberId), Integer.class);
        if (live == null || live == 0) throw new SchedulingException("That person was not found.");
        VolunteerBlockout b = new VolunteerBlockout();
        b.setAppClientId(cid); b.setFamilyMemberId(memberId); b.setStartDate(from); b.setEndDate(end);
        b.setNote(note == null || note.isBlank() ? null : (note.length() > 300 ? note.substring(0, 300) : note.trim()));
        b.setCreatedBy(by); b.setCreatedAt(LocalDateTime.now());
        return blockouts.save(b);
    }

    /** Removes one entry. {@code memberId} non-null restricts it to that member's own entries (Member Portal). */
    @Transactional
    public void removeBlockout(String clientId, long id, Integer memberId) {
        VolunteerBlockout b = blockouts.findByIdAndAppClientId(id, church(clientId)).orElse(null);
        if (b == null || b.isDeleteFlag() || (memberId != null && !memberId.equals(b.getFamilyMemberId()))) throw new SchedulingException("That entry was not found.");
        b.setDeleteFlag(true);
        blockouts.save(b);
    }

    public static Map<String, Object> view(VolunteerBlockout b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.getId()); m.put("memberId", b.getFamilyMemberId());
        m.put("from", b.getStartDate().toString()); m.put("to", b.getEndDate().toString()); m.put("note", b.getNote());
        return m;
    }
}
