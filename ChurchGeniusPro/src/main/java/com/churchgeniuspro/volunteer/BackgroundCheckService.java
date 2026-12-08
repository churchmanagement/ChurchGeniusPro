package com.churchgeniuspro.volunteer;

import com.churchgeniuspro.hibernate.VolunteerBackgroundCheck;
import com.churchgeniuspro.repository.VolunteerBackgroundCheckRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Background-check tracking for volunteers (2026-12-08).
 *
 * <p>The app does not run checks and does not talk to a screening company. A church admin
 * records where each volunteer's check stands and when it expires; the app shows it, warns
 * before it expires, and — for roles marked "requires a background check" — leaves people
 * without a current cleared check out of schedule suggestions
 * ({@link VolunteerSchedulingService#CANDIDATES}).
 *
 * <p>Only the outcome and its dates are kept: no report, no findings. Every query is scoped
 * to the church passed in.
 */
@Service
public class BackgroundCheckService {

    public static final Set<String> STATUSES = Set.of("NOT_STARTED", "REQUESTED", "IN_PROGRESS", "CLEARED", "NEEDS_REVIEW");
    /** Shown instead of CLEARED once the expiry date has passed. Never stored. */
    public static final String EXPIRED = "EXPIRED";
    public static final int EXPIRING_DAYS = 30;

    public static class CheckException extends RuntimeException {
        public CheckException(String message) { super(message); }
    }

    /** Every live volunteer of the church (a profile that is not deleted, a member that is not deleted). */
    static final String VOLUNTEERS = "SELECT fm.id AS member_id, fm.first_name, fm.last_name, vp.status AS profile_status "
            + "FROM volunteer_profile vp "
            + "JOIN family_member fm ON fm.id = vp.family_member_id AND fm.delete_flag = false "
            + "JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid AND f.delete_flag = false "
            + "WHERE vp.app_client_id = :cid AND vp.delete_flag = false ORDER BY LOWER(fm.first_name), LOWER(fm.last_name), fm.id";

    static final String LIVE_MEMBER = "SELECT COUNT(*) FROM family_member fm JOIN family f ON f.id = fm.family_id AND f.app_client_id = :cid "
            + "WHERE fm.id = :mid AND fm.delete_flag = false AND f.delete_flag = false";

    static final String ROLES = "SELECT id, role_name, ministry, COALESCE(requires_background_check, false) AS required FROM volunteer_role "
            + "WHERE app_client_id = :cid AND delete_flag = false ORDER BY LOWER(role_name), id";

    static final String SET_ROLE = "UPDATE volunteer_role SET requires_background_check = :required WHERE id = :role AND app_client_id = :cid AND delete_flag = false";

    private final VolunteerBackgroundCheckRepository checks;
    private final NamedParameterJdbcTemplate jdbc;

    public BackgroundCheckService(VolunteerBackgroundCheckRepository checks, NamedParameterJdbcTemplate jdbc) {
        this.checks = checks;
        this.jdbc = jdbc;
    }

    private static String church(String clientId) {
        if (clientId == null || clientId.isBlank()) throw new CheckException("Please sign in.");
        return clientId;
    }

    /** What to show: the stored status, except a cleared check past its expiry date reads as expired. */
    public static String shown(String status, LocalDate expiry, LocalDate today) {
        if (status == null) return "NOT_STARTED";
        return "CLEARED".equals(status) && expiry != null && expiry.isBefore(today) ? EXPIRED : status;
    }

    /** Cleared and still current on the date — the same rule the schedule suggestions use. */
    public static boolean current(String status, LocalDate expiry, LocalDate on) {
        return "CLEARED".equals(status) && (expiry == null || !expiry.isBefore(on));
    }

    private static String name(String first, String last) {
        String n = ((first == null ? "" : first.trim()) + " " + (last == null ? "" : last.trim())).trim();
        return n.isEmpty() ? "(no name)" : n;
    }

    private static Map<String, Object> view(int memberId, String name, String profileStatus, VolunteerBackgroundCheck c, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("memberId", memberId);
        m.put("name", name);
        m.put("volunteerStatus", profileStatus);
        m.put("status", shown(c == null ? null : c.getStatus(), c == null ? null : c.getExpiryDate(), today));
        m.put("storedStatus", c == null ? "NOT_STARTED" : c.getStatus());
        m.put("provider", c == null ? null : c.getProvider());
        m.put("checkDate", c == null || c.getCheckDate() == null ? null : c.getCheckDate().toString());
        m.put("expiryDate", c == null || c.getExpiryDate() == null ? null : c.getExpiryDate().toString());
        m.put("note", c == null ? null : c.getNote());
        boolean soon = c != null && "CLEARED".equals(c.getStatus()) && c.getExpiryDate() != null
                && !c.getExpiryDate().isBefore(today) && !c.getExpiryDate().isAfter(today.plusDays(EXPIRING_DAYS));
        m.put("expiringSoon", soon);
        return m;
    }

    /** Every volunteer with where their check stands, and the roles with their "required" setting. */
    @Transactional(readOnly = true)
    public Map<String, Object> overview(String clientId, LocalDate today) {
        String cid = church(clientId);
        Map<Integer, VolunteerBackgroundCheck> byMember = new HashMap<>();
        checks.findByAppClientId(cid).forEach(c -> byMember.put(c.getFamilyMemberId(), c));
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("cid", cid);
        List<Map<String, Object>> people = jdbc.query(VOLUNTEERS, p, (rs, i) -> view(rs.getInt("member_id"),
                name(rs.getString("first_name"), rs.getString("last_name")), rs.getString("profile_status"), byMember.get(rs.getInt("member_id")), today));
        List<Map<String, Object>> roles = jdbc.query(ROLES, p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roleId", rs.getLong("id")); m.put("roleName", rs.getString("role_name")); m.put("ministry", rs.getString("ministry"));
            m.put("required", rs.getBoolean("required"));
            return m;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("volunteers", people);
        out.put("roles", roles);
        out.put("expiringDays", EXPIRING_DAYS);
        return out;
    }

    private static String clean(String v, int max, String what) {
        if (v == null) return null;
        String t = v.trim();
        if (t.isEmpty()) return null;
        if (t.length() > max) throw new CheckException(what + " is too long (" + max + " characters at most).");
        return t;
    }

    /** Records where one volunteer's check stands. Creates the row the first time. */
    @Transactional
    public Map<String, Object> save(String clientId, int memberId, String status, String provider, LocalDate checkDate, LocalDate expiryDate, String note, String by, LocalDate today) {
        String cid = church(clientId);
        String st = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(st)) throw new CheckException("Choose a status.");
        if (checkDate != null && checkDate.isAfter(today)) throw new CheckException("The check date cannot be in the future.");
        if (checkDate != null && expiryDate != null && expiryDate.isBefore(checkDate)) throw new CheckException("The expiry date is before the check date.");
        if ("CLEARED".equals(st) && checkDate == null) throw new CheckException("Enter the date the check was cleared.");
        Integer live = jdbc.queryForObject(LIVE_MEMBER, new MapSqlParameterSource().addValue("cid", cid).addValue("mid", memberId), Integer.class);
        if (live == null || live == 0) throw new CheckException("That person was not found.");
        VolunteerBackgroundCheck c = checks.findByAppClientIdAndFamilyMemberId(cid, memberId).orElseGet(VolunteerBackgroundCheck::new);
        c.setAppClientId(cid);
        c.setFamilyMemberId(memberId);
        c.setStatus(st);
        c.setProvider(clean(provider, 200, "The provider"));
        c.setCheckDate(checkDate);
        c.setExpiryDate(expiryDate);
        c.setNote(clean(note, 500, "The note"));
        c.setUpdatedBy(by);
        c.setUpdatedAt(LocalDateTime.now());
        c = checks.save(c);
        return view(memberId, "", null, c, today);
    }

    /** Marks a role as requiring (or no longer requiring) a current cleared check. */
    @Transactional
    public void setRoleRequirement(String clientId, long roleId, boolean required) {
        int n = jdbc.update(SET_ROLE, new MapSqlParameterSource().addValue("cid", church(clientId)).addValue("role", roleId).addValue("required", required));
        if (n == 0) throw new CheckException("That role was not found.");
    }

    /** Cleared checks whose expiry date falls within the next {@value #EXPIRING_DAYS} days, soonest first. */
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> expiringSoon(String clientId, LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> v : (List<Map<String, Object>>) overview(clientId, today).get("volunteers")) {
            if (Boolean.TRUE.equals(v.get("expiringSoon"))) out.add(v);
        }
        out.sort((a, b) -> String.valueOf(a.get("expiryDate")).compareTo(String.valueOf(b.get("expiryDate"))));
        return out;
    }
}
