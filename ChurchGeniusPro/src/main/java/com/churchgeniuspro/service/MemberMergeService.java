package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.MemberMergeLog;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.FamilyRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.MemberMergeLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds people who look like the same person entered twice, and merges two of them
 * (2026-12-07).
 *
 * <h3>Finding</h3>
 * Read-only, one church at a time. Two live people are a possible duplicate when
 * their first and last names match (ignoring case and spacing) AND they share an
 * email address, a phone number (digits only) or a birthday. A name alone is never
 * enough.
 *
 * <h3>Merging</h3>
 * The person kept receives the removed person's history; the removed person is
 * SOFT-deleted (never erased) and the action is written to {@code member_merge_log}.
 * Everything runs in one transaction, so a failure changes nothing.
 * <ul>
 *   <li>Both must be live people of the SAME church — the church of the session, never
 *       a parameter.</li>
 *   <li>A person with a Member Portal login cannot be the one removed (their sign-in
 *       would stop working): keep that one instead. If both have a login the merge is
 *       refused.</li>
 *   <li>The head of a family that still has other people cannot be removed (removing a
 *       head removes the family): keep the head, or change the head first.</li>
 *   <li>Rows move table by table ({@link #MOVES}). Where the kept person already has
 *       the same thing (already in that group, already pledged to that campaign,
 *       already marked present that day) the removed person's row is left where it is
 *       rather than creating a double.</li>
 *   <li>Personal settings and derived data stay with the removed record (preferences,
 *       attendance code, Song Book access, blocks, reports, engagement snapshots).</li>
 *   <li>The kept person's own details win; only details they have BLANK are filled.</li>
 * </ul>
 */
@Service
public class MemberMergeService {

    private static final Logger LOG = LoggerFactory.getLogger(MemberMergeService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Most pairs one "possible duplicates" list returns. */
    public static final int MAX_PAIRS = 200;

    /**
     * One column that points at a person.
     *
     * @param tenantColumn the table's church column — every statement is scoped by it
     * @param softDelete   the table has {@code delete_flag}; deleted rows never block a move
     * @param sameAs       columns that make two rows "the same thing"; when the kept person
     *                     already has a live row with the same values, the row is not moved
     * @param label        what the screen calls these rows
     */
    record Move(String table, String column, String tenantColumn, boolean softDelete, List<String> sameAs, String label) {
        String key() { return table + "." + column; }
    }

    /** Every table a merge touches. Fixed identifiers only — nothing here comes from a request. */
    static final List<Move> MOVES = List.of(
            new Move("income", "member_id", "app_client_id", true, List.of(), "Giving entries"),
            new Move("donation", "member_id", "client_id", false, List.of(), "Online donations"),
            new Move("donation", "matched_member_id", "client_id", false, List.of(), "Online donations matched to this person"),
            new Move("pledge_member", "family_member_id", "client_id", true, List.of("campaign_id"), "Pledges"),
            new Move("group_member", "family_member_id", "app_client_id", true, List.of("group_id"), "Group memberships"),
            new Move("attendance_record", "family_member_id", "client_id", true, List.of("attendance_date", "service_type_id"), "Attendance records"),
            new Move("event_volunteer", "family_member_id", "app_client_id", true, List.of("event_id"), "Event volunteer sign-ups"),
            new Move("volunteer_assignment", "family_member_id", "app_client_id", true, List.of("event_id", "event_date", "role_id"), "Volunteer assignments"),
            new Move("volunteer_profile", "family_member_id", "app_client_id", true, List.of("app_client_id"), "Volunteer profile"),
            new Move("km_volunteer", "family_member_id", "client_id", true, List.of("classroom_id"), "Kids ministry volunteer"),
            new Move("prayer_volunteer", "family_member_id", "client_id", true, List.of("client_id"), "Prayer volunteer"),
            new Move("km_child", "family_member_id", "client_id", true, List.of(), "Kids ministry child record"),
            new Move("km_checkin", "guardian_member_id", "client_id", false, List.of(), "Kids check-ins as guardian"),
            new Move("ss_student", "family_member_id", "client_id", true, List.of("class_id"), "Class enrolments"),
            new Move("follow_up", "assigned_member_id", "client_id", true, List.of(), "Follow-ups assigned"),
            new Move("connect_submission", "member_id", "client_id", true, List.of(), "Connect cards"),
            new Move("connect_submission", "assigned_member_id", "client_id", true, List.of(), "Connect cards assigned"),
            new Move("public_prayer_request", "assigned_member_id", "client_id", true, List.of(), "Prayer requests assigned"),
            new Move("meeting", "location_member_id", "app_client_id", true, List.of(), "Meetings held at this person's address"),
            new Move("pc_sermon", "preacher_member_id", "app_client_id", false, List.of(), "Sermons as preacher"),
            new Move("member_message", "sender_member_id", "app_client_id", false, List.of(), "Messages sent"),
            new Move("member_message", "recipient_member_id", "app_client_id", false, List.of(), "Messages received"));

    @PersistenceContext
    private EntityManager em;

    private final FamilyMemberRepository members;
    private final FamilyRepository families;
    private final LoginRepository logins;
    private final MemberMergeLogRepository log;

    public MemberMergeService(FamilyMemberRepository members, FamilyRepository families,
                              LoginRepository logins, MemberMergeLogRepository log) {
        this.members = members;
        this.families = families;
        this.log = log;
        this.logins = logins;
    }

    // ── finding ────────────────────────────────────────────────────────────

    /** Possible duplicate pairs among the church's live people, strongest evidence first. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> possibleDuplicates(String appClientId) {
        requireTenant(appClientId);
        Map<String, List<FamilyMember>> byName = new LinkedHashMap<>();
        for (FamilyMember m : members.findAllWithFamilyByAppUser(appClientId)) {
            String key = nameKey(m);
            if (key != null) byName.computeIfAbsent(key, k -> new ArrayList<>()).add(m);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<FamilyMember> same : byName.values()) {
            for (int i = 0; i < same.size() && out.size() < MAX_PAIRS; i++) {
                for (int j = i + 1; j < same.size() && out.size() < MAX_PAIRS; j++) {
                    List<String> why = evidence(same.get(i), same.get(j));
                    if (why.isEmpty()) continue;
                    Map<String, Object> pair = new LinkedHashMap<>();
                    pair.put("a", view(same.get(i)));
                    pair.put("b", view(same.get(j)));
                    pair.put("matchedOn", why);
                    out.add(pair);
                }
            }
        }
        out.sort((x, y) -> ((List<?>) y.get("matchedOn")).size() - ((List<?>) x.get("matchedOn")).size());
        return out;
    }

    static String nameKey(FamilyMember m) {
        String f = norm(m.getFirstName()), l = norm(m.getLastName());
        return f.isEmpty() || l.isEmpty() ? null : f + "|" + l;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase().replaceAll("[^\\p{L}\\p{Nd}]+", "");
    }

    static String digits(String s) {
        if (s == null) return "";
        String d = s.replaceAll("\\D", "");
        if (d.length() == 11 && d.startsWith("1")) d = d.substring(1);       // +1 (913) … = (913) …
        return d.length() < 7 ? "" : d;
    }

    /** What two same-named people have in common; empty = not a duplicate. */
    static List<String> evidence(FamilyMember a, FamilyMember b) {
        List<String> why = new ArrayList<>();
        String ea = a.getEmail() == null ? "" : a.getEmail().trim().toLowerCase();
        String eb = b.getEmail() == null ? "" : b.getEmail().trim().toLowerCase();
        if (!ea.isEmpty() && ea.equals(eb)) why.add("email");
        String pa = digits(a.getPhone());
        if (!pa.isEmpty() && pa.equals(digits(b.getPhone()))) why.add("phone");
        if (a.getBirthdayMonth() != null && a.getBirthdayDay() != null
                && a.getBirthdayMonth().equals(b.getBirthdayMonth()) && a.getBirthdayDay().equals(b.getBirthdayDay())
                && (a.getBirthdayYear() == null || b.getBirthdayYear() == null || a.getBirthdayYear().equals(b.getBirthdayYear()))) {
            why.add("birthday");
        }
        return why;
    }

    private Map<String, Object> view(FamilyMember m) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.getId());
        v.put("name", name(m));
        v.put("role", m.getRole());
        v.put("memberType", m.getMemberType());
        v.put("email", m.getEmail());
        v.put("phone", m.getPhone());
        v.put("birthday", m.getBirthdayMonth() == null || m.getBirthdayDay() == null ? null
                : m.getBirthdayMonth() + "/" + m.getBirthdayDay() + (m.getBirthdayYear() == null ? "" : "/" + m.getBirthdayYear()));
        v.put("familyId", m.getFamily() == null ? null : m.getFamily().getId());
        v.put("city", m.getCity());
        v.put("hasPortalLogin", hasPortalLogin(m));
        v.put("added", m.getCreatedDate() == null ? null : new java.text.SimpleDateFormat("yyyy-MM-dd").format(m.getCreatedDate()));
        return v;
    }

    private static String name(FamilyMember m) {
        return ((m.getFirstName() == null ? "" : m.getFirstName()) + " " + (m.getLastName() == null ? "" : m.getLastName())).trim();
    }

    private boolean hasPortalLogin(FamilyMember m) {
        return m.getMemberRef() != null && !m.getMemberRef().isBlank()
                && logins.findByClientId(m.getMemberRef()).isPresent();
    }

    // ── preview and merge ──────────────────────────────────────────────────

    /** What a merge would do, without doing it. Throws with the reason when it is not allowed. */
    @Transactional(readOnly = true)
    public Map<String, Object> preview(String appClientId, Integer keepId, Integer removeId) {
        Pair p = load(appClientId, keepId, removeId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keep", view(p.keep));
        out.put("remove", view(p.remove));
        List<Map<String, Object>> moves = new ArrayList<>();
        for (Move mv : MOVES) {
            long n = count(mv, appClientId, p.keep.getId(), p.remove.getId());
            long stay = total(mv, appClientId, p.remove.getId()) - n;
            if (n == 0 && stay == 0) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", mv.label());
            row.put("moves", n);
            row.put("stays", stay);
            moves.add(row);
        }
        out.put("moves", moves);
        out.put("fills", fillable(p.keep, p.remove));
        out.put("familyRemoved", p.removeFamilyToo);
        return out;
    }

    /** Merges {@code removeId} into {@code keepId}. One transaction: all of it or none of it. */
    @Transactional
    public Map<String, Object> merge(String appClientId, Integer keepId, Integer removeId, String actor) {
        Pair p = load(appClientId, keepId, removeId);
        Map<String, Long> moved = new LinkedHashMap<>();
        for (Move mv : MOVES) {
            int n = move(mv, appClientId, p.keep.getId(), p.remove.getId());
            if (n > 0) moved.put(mv.key(), (long) n);
        }
        List<String> filled = fill(p.keep, p.remove);
        if (!filled.isEmpty()) members.save(p.keep);

        p.remove.setDeleteFlag(true);
        members.save(p.remove);
        Integer removedFamilyId = null;
        if (p.removeFamilyToo && p.remove.getFamily() != null) {
            Family f = p.remove.getFamily();
            f.setDeleteFlag(true);
            families.save(f);
            removedFamilyId = f.getId();
        }

        MemberMergeLog row = new MemberMergeLog();
        row.setAppClientId(appClientId);
        row.setKeptMemberId(p.keep.getId());
        row.setRemovedMemberId(p.remove.getId());
        row.setKeptName(name(p.keep));
        row.setRemovedName(name(p.remove));
        row.setMovedJson(json(moved));
        row.setFilledJson(json(filled));
        row.setFamilyRemoved(removedFamilyId != null);
        row.setRemovedFamilyId(removedFamilyId);
        row.setMergedBy(actor);
        row.setMergedAt(LocalDateTime.now());
        log.save(row);
        LOG.info("People merged: church={} kept={} removed={} tables={} by={}", appClientId, p.keep.getId(), p.remove.getId(), moved.size(), actor);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keptId", p.keep.getId());
        out.put("removedId", p.remove.getId());
        out.put("moved", moved);
        out.put("filled", filled);
        out.put("familyRemoved", removedFamilyId != null);
        return out;
    }

    private record Pair(FamilyMember keep, FamilyMember remove, boolean removeFamilyToo) { }

    private static void requireTenant(String appClientId) {
        if (appClientId == null || appClientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
    }

    private Pair load(String appClientId, Integer keepId, Integer removeId) {
        requireTenant(appClientId);
        if (keepId == null || removeId == null) throw new IllegalArgumentException("Choose the two people to merge.");
        if (keepId.equals(removeId)) throw new IllegalArgumentException("Choose two different people.");
        FamilyMember keep = own(appClientId, keepId), remove = own(appClientId, removeId);
        boolean keepLogin = hasPortalLogin(keep), removeLogin = hasPortalLogin(remove);
        if (keepLogin && removeLogin) {
            throw new IllegalArgumentException("Both people have a Member Portal login, so they cannot be merged. "
                    + "Remove one login first (Users → Member Portal), then merge.");
        }
        if (removeLogin) {
            throw new IllegalArgumentException(name(remove) + " has a Member Portal login. Keep that record and remove the other one instead.");
        }
        boolean removeFamilyToo = false;
        Family rf = remove.getFamily();
        boolean sameFamily = rf != null && keep.getFamily() != null && rf.getId().equals(keep.getFamily().getId());
        if (rf != null && !sameFamily) {
            long others = members.findActiveMembersByFamilyId(rf.getId()).stream().filter(m -> !m.getId().equals(remove.getId())).count();
            boolean head = "Head".equalsIgnoreCase(remove.getRole()) || "Head of Household".equalsIgnoreCase(remove.getRole());
            if (head && others > 0) {
                throw new IllegalArgumentException(name(remove) + " is the head of a family with other people in it. "
                        + "Keep that record instead, or choose a new head for that family first.");
            }
            removeFamilyToo = others == 0;
        } else if (sameFamily) {
            boolean head = "Head".equalsIgnoreCase(remove.getRole()) || "Head of Household".equalsIgnoreCase(remove.getRole());
            if (head) throw new IllegalArgumentException(name(remove) + " is the head of the family. Keep that record and remove the other one instead.");
        }
        return new Pair(keep, remove, removeFamilyToo);
    }

    /** The live person with this id IN THIS CHURCH, or an error that does not say whether the id exists elsewhere. */
    private FamilyMember own(String appClientId, Integer id) {
        FamilyMember m = members.findById(id).orElse(null);
        String tenant = m == null ? null
                : (m.getFamily() != null && m.getFamily().getAppClientId() != null ? m.getFamily().getAppClientId() : m.getAppClientId());
        if (m == null || m.isDeleteFlag() || !appClientId.equals(tenant)
                || (m.getFamily() != null && m.getFamily().isDeleteFlag())) {
            throw new IllegalArgumentException("That person was not found. Refresh the list and try again.");
        }
        return m;
    }

    // ── SQL (fixed identifiers from MOVES; only ids and the church are parameters) ──

    private static String live(Move mv, String alias) {
        return mv.softDelete() ? " AND " + alias + ".delete_flag = false" : "";
    }

    /** The WHERE clause selecting the removed person's rows that may move. */
    private static String movable(Move mv) {
        StringBuilder sb = new StringBuilder(" WHERE t." + mv.column() + " = :r AND t." + mv.tenantColumn() + " = :c");
        if ("member_message".equals(mv.table())) {
            // A message between the two would become a message to oneself: leave it.
            String other = mv.column().startsWith("sender") ? "recipient_member_id" : "sender_member_id";
            sb.append(" AND t.").append(other).append(" <> :k");
        }
        if (!mv.sameAs().isEmpty()) {
            sb.append(" AND NOT EXISTS (SELECT 1 FROM ").append(mv.table()).append(" k WHERE k.").append(mv.column())
              .append(" = :k AND k.").append(mv.tenantColumn()).append(" = :c").append(live(mv, "k"));
            for (String col : mv.sameAs()) sb.append(" AND k.").append(col).append(" IS NOT DISTINCT FROM t.").append(col);
            sb.append(")");
        }
        return sb.toString();
    }

    private long count(Move mv, String c, Integer k, Integer r) {
        String sql = "SELECT COUNT(*) FROM " + mv.table() + " t" + movable(mv);
        jakarta.persistence.Query q = em.createNativeQuery(sql).setParameter("r", r).setParameter("c", c);
        if (sql.contains(":k")) q.setParameter("k", k);          // only moves with a "same thing" rule mention the kept person
        return ((Number) q.getSingleResult()).longValue();
    }

    private long total(Move mv, String c, Integer r) {
        Number n = (Number) em.createNativeQuery("SELECT COUNT(*) FROM " + mv.table() + " t WHERE t." + mv.column()
                        + " = :r AND t." + mv.tenantColumn() + " = :c")
                .setParameter("r", r).setParameter("c", c).getSingleResult();
        return n.longValue();
    }

    private int move(Move mv, String c, Integer k, Integer r) {
        return em.createNativeQuery("UPDATE " + mv.table() + " t SET " + mv.column() + " = :k" + movable(mv))
                .setParameter("r", r).setParameter("k", k).setParameter("c", c).executeUpdate();
    }

    // ── filling blanks ─────────────────────────────────────────────────────

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static List<String> fillable(FamilyMember keep, FamilyMember remove) {
        List<String> f = new ArrayList<>();
        if (blank(keep.getEmail()) && !blank(remove.getEmail())) f.add("email");
        if (blank(keep.getPhone()) && !blank(remove.getPhone())) f.add("phone");
        if (blank(keep.getMiddleName()) && !blank(remove.getMiddleName())) f.add("middle name");
        if (blank(keep.getGender()) && !blank(remove.getGender())) f.add("gender");
        if (keep.getBirthdayMonth() == null && keep.getBirthdayDay() == null && remove.getBirthdayMonth() != null && remove.getBirthdayDay() != null) f.add("birthday");
        if (keep.getAnniversaryMonth() == null && keep.getAnniversaryDay() == null && remove.getAnniversaryMonth() != null && remove.getAnniversaryDay() != null) f.add("anniversary");
        if (blank(keep.getAddress1()) && blank(keep.getCity()) && (!blank(remove.getAddress1()) || !blank(remove.getCity()))) f.add("address");
        return f;
    }

    private static List<String> fill(FamilyMember keep, FamilyMember remove) {
        List<String> f = fillable(keep, remove);
        for (String what : f) {
            switch (what) {
                case "email" -> keep.setEmail(remove.getEmail());
                case "phone" -> keep.setPhone(remove.getPhone());
                case "middle name" -> keep.setMiddleName(remove.getMiddleName());
                case "gender" -> keep.setGender(remove.getGender());
                case "birthday" -> {
                    keep.setBirthdayMonth(remove.getBirthdayMonth());
                    keep.setBirthdayDay(remove.getBirthdayDay());
                    keep.setBirthdayYear(remove.getBirthdayYear());
                }
                case "anniversary" -> {
                    keep.setAnniversaryMonth(remove.getAnniversaryMonth());
                    keep.setAnniversaryDay(remove.getAnniversaryDay());
                    keep.setAnniversaryYear(remove.getAnniversaryYear());
                }
                case "address" -> {
                    keep.setAddress1(remove.getAddress1());
                    keep.setAddress2(remove.getAddress2());
                    keep.setCity(remove.getCity());
                    keep.setState(remove.getState());
                    keep.setPinCode(remove.getPinCode());
                    keep.setCountry(remove.getCountry());
                }
                default -> { }
            }
        }
        return f;
    }

    private static String json(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { return "{}"; }
    }

    /** Recent merges of this church, newest first, for the screen. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> history(String appClientId) {
        requireTenant(appClientId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (MemberMergeLog l : log.findTop50ByAppClientIdOrderByMergedAtDesc(appClientId)) {
            Map<String, Object> m = new HashMap<>();
            m.put("kept", l.getKeptName());
            m.put("removed", l.getRemovedName());
            m.put("by", l.getMergedBy());
            m.put("at", l.getMergedAt() == null ? null : l.getMergedAt().toString());
            out.add(m);
        }
        return out;
    }
}
