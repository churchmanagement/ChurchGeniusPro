package com.churchgeniuspro.worship;

import com.churchgeniuspro.hibernate.WorshipGroupMember;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Rotation rules of Automatic Assignment (2027-01-02), shared by Generate and Extend Schedule.
 *
 * <p>An instrument's people are grouped by {@code rotationOrder}; each group is one "level" and
 * everybody in a level serves together. Levels are used in ascending order, one per date, and wrap
 * around. People without an order never take part. Pure functions: nothing is read or written here.
 */
public final class WorshipRotation {

    /** Where an instrument's rotation goes next. {@code level} is the index into the levels. */
    public record Next(int level, boolean clear) {}

    /** How many recent dates {@link #next} looks at, at the least. */
    private static final int MIN_WINDOW = 6;

    private WorshipRotation() {}

    /** One instrument's levels, lowest rotation order first. Empty when nobody has an order. */
    public static List<List<WorshipGroupMember>> levels(List<WorshipGroupMember> members) {
        TreeMap<Integer, List<WorshipGroupMember>> byOrder = new TreeMap<>();
        for (WorshipGroupMember m : members) {
            if (m.getRotationOrder() == null) continue;
            byOrder.computeIfAbsent(m.getRotationOrder(), k -> new ArrayList<>()).add(m);
        }
        return new ArrayList<>(byOrder.values());
    }

    /** One slot's member rows, in the shape the Automatic tab has always received. */
    public static List<Map<String, Object>> memberRows(List<WorshipGroupMember> level) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < level.size(); i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("memberName",    level.get(i).getMemberName());
            row.put("rotationOrder", level.get(i).getRotationOrder());
            row.put("sortOrder",     i);
            rows.add(row);
        }
        return rows;
    }

    /**
     * Works out which level follows the saved schedule. The position is not stored, so each recent
     * date votes: "I show level X, k dates before the end, so the next one is X + k + 1". The
     * position most dates agree on wins, which keeps one or two hand-made swaps from moving the
     * whole rotation. A tie goes to the position the more recent date supports.
     *
     * @param history the instrument's assigned names per saved date, MOST RECENT FIRST
     * @return {@code clear == false} when no position is supported by at least half of the votes;
     *         the caller must then ask for the starting order instead of guessing
     */
    public static Next next(List<List<WorshipGroupMember>> levels, List<Set<String>> history) {
        int n = levels.size();
        if (n <= 1) return new Next(0, true);
        List<Set<String>> names = levels.stream()
                .map(l -> l.stream().map(m -> key(m.getMemberName())).collect(Collectors.toSet()))
                .collect(Collectors.toList());
        int[] votes = new int[n];
        int[] latest = new int[n];                       // offset of the most recent supporter
        Arrays.fill(latest, Integer.MAX_VALUE);
        int voters = 0;
        int window = Math.min(history.size(), Math.max(MIN_WINDOW, 2 * n));
        for (int back = 0; back < window; back++) {
            Set<String> shown = history.get(back).stream().map(WorshipRotation::key).collect(Collectors.toSet());
            if (shown.isEmpty()) continue;
            List<Integer> hits = new ArrayList<>();
            for (int l = 0; l < n; l++) if (names.get(l).equals(shown)) hits.add(l);
            if (hits.isEmpty()) {                        // edited date: count it when it still points at ONE level
                for (int l = 0; l < n; l++) if (!Collections.disjoint(names.get(l), shown)) hits.add(l);
                if (hits.size() != 1) continue;
            }
            voters++;
            for (int l : hits) {
                int next = (l + back + 1) % n;
                votes[next]++;
                latest[next] = Math.min(latest[next], back);
            }
        }
        if (voters == 0) return new Next(0, false);
        int best = 0;
        for (int l = 1; l < n; l++)
            if (votes[l] > votes[best] || (votes[l] == votes[best] && latest[l] < latest[best])) best = l;
        return new Next(best, votes[best] * 2 >= voters);
    }

    /** Names are compared without regard to case or extra spaces. */
    public static String key(String name) {
        return name == null ? "" : name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
