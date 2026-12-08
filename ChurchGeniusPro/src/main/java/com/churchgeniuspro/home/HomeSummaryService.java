package com.churchgeniuspro.home;

import com.churchgeniuspro.hibernate.FollowUp;
import com.churchgeniuspro.hibernate.PrayerRequest;
import com.churchgeniuspro.hibernate.WorshipAssignment;
import com.churchgeniuspro.hibernate.WorshipAssignmentMember;
import com.churchgeniuspro.hibernate.WorshipSong;
import com.churchgeniuspro.repository.FollowUpRepository;
import com.churchgeniuspro.repository.PrayerRequestRepository;
import com.churchgeniuspro.repository.WorshipAssignmentMemberRepository;
import com.churchgeniuspro.repository.WorshipAssignmentRepository;
import com.churchgeniuspro.repository.WorshipGroupRepository;
import com.churchgeniuspro.repository.WorshipInstrumentRepository;
import com.churchgeniuspro.repository.WorshipSongRepository;
import com.churchgeniuspro.util.AppClock;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The three "what needs me" sections on the home page (2026-12-07): my open
 * follow-ups, the newest open prayer requests, and the next service plan.
 *
 * <p>Read-only, and short on purpose: each returns a handful of rows and a count,
 * never a full list — the pages behind them stay the place to work. Everything is
 * scoped to the church passed in, which the controller takes from the session.
 * Who may see which section is decided before this class is reached (see
 * {@code PermissionApiCatalog}); nothing here widens what the pages already show.
 */
@Service
public class HomeSummaryService {

    static final int ROWS = 5;
    /** How far ahead "the next service" looks. */
    static final int PLAN_DAYS_AHEAD = 14;
    private static final List<String> OPEN_FOLLOW_UP = List.of("PENDING", "MISSED");

    private final FollowUpRepository followUps;
    private final PrayerRequestRepository prayers;
    private final WorshipAssignmentRepository assignments;
    private final WorshipAssignmentMemberRepository assignmentMembers;
    private final WorshipInstrumentRepository instruments;
    private final WorshipGroupRepository groups;
    private final WorshipSongRepository songs;

    public HomeSummaryService(FollowUpRepository followUps, PrayerRequestRepository prayers,
                              WorshipAssignmentRepository assignments,
                              WorshipAssignmentMemberRepository assignmentMembers,
                              WorshipInstrumentRepository instruments, WorshipGroupRepository groups,
                              WorshipSongRepository songs) {
        this.followUps = followUps;
        this.prayers = prayers;
        this.assignments = assignments;
        this.assignmentMembers = assignmentMembers;
        this.instruments = instruments;
        this.groups = groups;
        this.songs = songs;
    }

    private static String church(String clientId) {
        if (clientId == null || clientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
        return clientId;
    }

    /**
     * Open follow-ups assigned to this login, the most overdue first. An administrator
     * also gets the number open across the church, because the Follow-Ups page shows an
     * administrator all of them; everyone else sees only their own there, and here.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> followUps(String clientId, String username, boolean admin) {
        String c = church(clientId);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        long mine = 0;
        if (username != null && !username.isBlank()) {
            LocalDate today = AppClock.today();
            SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd");
            for (FollowUp f : followUps.aiFindByAssigneeAndStatuses(c, username, OPEN_FOLLOW_UP, PageRequest.of(0, ROWS))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", f.getId());
                m.put("title", f.getTitle());
                m.put("priority", f.getPriority());
                m.put("status", f.getStatus());
                m.put("linkedLabel", f.getLinkedLabel());
                String due = f.getDueDate() == null ? null : day.format(f.getDueDate());
                m.put("dueDate", due);
                m.put("overdue", due != null && LocalDate.parse(due).isBefore(today));
                rows.add(m);
            }
            mine = followUps.aiCountByAssigneeAndStatuses(c, username, OPEN_FOLLOW_UP);
        }
        out.put("items", rows);
        out.put("mine", mine);
        if (admin) out.put("churchOpen", followUps.aiCountByStatuses(c, OPEN_FOLLOW_UP));
        return out;
    }

    /** The newest open prayer requests: title, who asked and status. Never the description. */
    @Transactional(readOnly = true)
    public Map<String, Object> prayer(String clientId) {
        String c = church(clientId);
        List<Map<String, Object>> rows = new ArrayList<>();
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd");
        for (PrayerRequest p : prayers.homeFindOpenNewest(c, PageRequest.of(0, ROWS))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("title", p.getTitle());
            m.put("requesterName", p.getRequesterName());
            m.put("status", p.getStatus());
            m.put("createdAt", p.getCreatedAt() == null ? null : day.format(p.getCreatedAt()));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows);
        out.put("open", prayers.aiCountOpen(c));
        return out;
    }

    /**
     * The next service with a worship plan, today or within two weeks: its date and, for each
     * team scheduled that day, who is serving and the songs chosen. Skipped dates are left out.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> nextService(String clientId) {
        String c = church(clientId);
        LocalDate today = AppClock.today();
        List<WorshipAssignment> upcoming = assignments
                .findByClientIdAndAssignmentDateBetweenAndDeleteFlagFalse(c, today, today.plusDays(PLAN_DAYS_AHEAD))
                .stream().filter(a -> !a.isSkipped() && a.getAssignmentDate() != null)
                .sorted(Comparator.comparing(WorshipAssignment::getAssignmentDate).thenComparing(WorshipAssignment::getId))
                .collect(Collectors.toList());
        Map<String, Object> out = new LinkedHashMap<>();
        if (upcoming.isEmpty()) {
            out.put("date", null);
            out.put("teams", List.of());
            return out;
        }
        LocalDate date = upcoming.get(0).getAssignmentDate();
        List<WorshipAssignment> thatDay = upcoming.stream().filter(a -> date.equals(a.getAssignmentDate())).collect(Collectors.toList());

        List<Long> ids = thatDay.stream().map(WorshipAssignment::getId).collect(Collectors.toList());
        Map<Long, List<WorshipAssignmentMember>> people = new HashMap<>();
        for (WorshipAssignmentMember m : assignmentMembers.findByAssignmentIdInOrderBySortOrderAsc(ids)) {
            // The rows are reached through this church's own assignments; the extra check costs nothing.
            if (m.getClientId() != null && !c.equals(m.getClientId())) continue;
            people.computeIfAbsent(m.getAssignmentId(), k -> new ArrayList<>()).add(m);
        }
        Set<Long> instrumentIds = people.values().stream().flatMap(List::stream)
                .map(WorshipAssignmentMember::getInstrumentId).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> instrumentNames = new HashMap<>();
        if (!instrumentIds.isEmpty()) {
            instruments.findByIdIn(instrumentIds).forEach(i -> instrumentNames.put(i.getId(), i.getInstrumentName()));
        }
        Map<Long, String> groupNames = new HashMap<>();
        groups.findAllById(thatDay.stream().map(WorshipAssignment::getGroupId).filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .forEach(g -> { if (c.equals(g.getClientId())) groupNames.put(g.getId(), g.getGroupName()); });

        List<Map<String, Object>> teams = new ArrayList<>();
        Set<Long> seenGroups = new java.util.HashSet<>();
        for (WorshipAssignment a : thatDay) {
            if (!seenGroups.add(a.getGroupId())) continue;          // one card per team, even with a manual and an automatic plan
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("groupName", groupNames.getOrDefault(a.getGroupId(), "Worship team"));
            List<Map<String, Object>> serving = new ArrayList<>();
            for (WorshipAssignmentMember m : people.getOrDefault(a.getId(), List.of())) {
                if (m.getMemberName() == null || m.getMemberName().isBlank()) continue;
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("name", m.getMemberName());
                s.put("role", instrumentNames.getOrDefault(m.getInstrumentId(), ""));
                serving.add(s);
            }
            t.put("serving", serving);
            List<String> titles = new ArrayList<>();
            if (a.getGroupId() != null) {
                for (WorshipSong s : songs.findByClientIdAndGroupIdAndServiceDateAndDeleteFlagFalseOrderBySortOrderAsc(c, a.getGroupId(), date)) {
                    if (s.isHeading() || s.getSongTitle() == null || s.getSongTitle().isBlank()) continue;
                    if (!titles.contains(s.getSongTitle())) titles.add(s.getSongTitle());
                }
            }
            t.put("songs", titles);
            teams.add(t);
        }
        out.put("date", date.toString());
        out.put("daysAway", (int) java.time.temporal.ChronoUnit.DAYS.between(today, date));
        out.put("teams", teams);
        return out;
    }
}
