package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.*;
import com.churchgeniuspro.repository.*;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.worship.WorshipRotation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.transaction.Transactional;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.DayOfWeek;
import java.util.*;
import java.util.stream.Collectors;

/**
 * REST API for the Worship Planning feature.
 */
@RestController
@RequestMapping("/api/worship")
public class WorshipPlanningController {

    private final WorshipGroupRepository             groupRepo;
    private final WorshipInstrumentRepository        instrumentRepo;
    private final WorshipGroupMemberRepository       groupMemberRepo;
    private final WorshipAssignmentRepository        assignmentRepo;
    private final WorshipAssignmentMemberRepository  assignmentMemberRepo;
    private final WorshipSongRepository              songRepo;

    public WorshipPlanningController(
            WorshipGroupRepository groupRepo,
            WorshipInstrumentRepository instrumentRepo,
            WorshipGroupMemberRepository groupMemberRepo,
            WorshipAssignmentRepository assignmentRepo,
            WorshipAssignmentMemberRepository assignmentMemberRepo,
            WorshipSongRepository songRepo) {
        this.groupRepo            = groupRepo;
        this.instrumentRepo       = instrumentRepo;
        this.groupMemberRepo      = groupMemberRepo;
        this.assignmentRepo       = assignmentRepo;
        this.assignmentMemberRepo = assignmentMemberRepo;
        this.songRepo             = songRepo;
    }

    // ======================================================================
    // GROUPS
    // ======================================================================

    @GetMapping("/groups")
    public ResponseEntity<?> getGroups(HttpServletRequest request) {
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        List<WorshipGroup> groups = groupRepo.findByClientIdAndDeleteFlagFalse(clientId);
        return ResponseEntity.ok(buildGroupTrees(groups));
    }

    @PostMapping("/groups")
    public ResponseEntity<?> createGroup(@RequestBody Map<String, Object> body,
                                         HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        String name = str(body.get("groupName"));
        if (name == null || name.isBlank())
            return ResponseEntity.badRequest().body(Map.of("error", "Group name is required."));
        WorshipGroup g = new WorshipGroup();
        g.setClientId(clientId);
        g.setGroupName(name);
        groupRepo.save(g);
        return ResponseEntity.ok(buildGroupTree(g));
    }

    @PutMapping("/groups/{id}")
    public ResponseEntity<?> updateGroup(@PathVariable Long id,
                                         @RequestBody Map<String, Object> body,
                                         HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipGroup> opt = groupRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId))
            return ResponseEntity.notFound().build();
        String name = str(body.get("groupName"));
        if (name == null || name.isBlank())
            return ResponseEntity.badRequest().body(Map.of("error", "Group name is required."));
        WorshipGroup g = opt.get();
        g.setGroupName(name);
        groupRepo.save(g);
        return ResponseEntity.ok(Map.of("success", true));
    }

    @DeleteMapping("/groups/{id}")
    public ResponseEntity<?> deleteGroup(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipGroup> opt = groupRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId))
            return ResponseEntity.notFound().build();
        WorshipGroup g = opt.get();
        g.setDeleteFlag(true);
        groupRepo.save(g);
        return ResponseEntity.ok(Map.of("success", true));
    }

    // ======================================================================
    // INSTRUMENTS
    // ======================================================================

    @PostMapping("/instruments")
    public ResponseEntity<?> createInstrument(@RequestBody Map<String, Object> body,
                                               HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long groupId = longVal(body.get("groupId"));
        String name  = str(body.get("instrumentName"));
        if (groupId == null) return ResponseEntity.badRequest().body(Map.of("error", "groupId required."));
        if (name == null || name.isBlank()) return ResponseEntity.badRequest().body(Map.of("error", "Instrument name required."));
        Optional<WorshipGroup> grp = groupRepo.findById(groupId);
        if (grp.isEmpty() || !grp.get().getClientId().equals(clientId))
            return ResponseEntity.status(403).build();
        WorshipInstrument inst = new WorshipInstrument();
        inst.setClientId(clientId);
        inst.setGroupId(groupId);
        inst.setInstrumentName(name);
        instrumentRepo.save(inst);
        return ResponseEntity.ok(Map.of("id", inst.getId(), "instrumentName", inst.getInstrumentName(), "groupId", groupId));
    }

    @PutMapping("/instruments/{id}")
    public ResponseEntity<?> updateInstrument(@PathVariable Long id,
                                               @RequestBody Map<String, Object> body,
                                               HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipInstrument> opt = instrumentForTenant(id, clientId);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        String name = str(body.get("instrumentName"));
        if (name == null || name.isBlank()) return ResponseEntity.badRequest().body(Map.of("error", "Instrument name required."));
        WorshipInstrument inst = opt.get();
        inst.setInstrumentName(name);
        instrumentRepo.save(inst);
        return ResponseEntity.ok(Map.of("success", true));
    }

    @DeleteMapping("/instruments/{id}")
    public ResponseEntity<?> deleteInstrument(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipInstrument> opt = instrumentForTenant(id, clientId);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        WorshipInstrument inst = opt.get();
        inst.setDeleteFlag(true);
        instrumentRepo.save(inst);
        return ResponseEntity.ok(Map.of("success", true));
    }

    // ======================================================================
    // GROUP MEMBERS
    // ======================================================================

    @PostMapping("/members")
    public ResponseEntity<?> createMember(@RequestBody Map<String, Object> body,
                                          HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long   instrumentId   = longVal(body.get("instrumentId"));
        String memberName     = str(body.get("memberName"));
        Integer rotationOrder = intVal(body.get("rotationOrder"));
        if (instrumentId == null) return ResponseEntity.badRequest().body(Map.of("error", "instrumentId required."));
        if (memberName == null || memberName.isBlank()) return ResponseEntity.badRequest().body(Map.of("error", "Member name required."));
        if (instrumentForTenant(instrumentId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        WorshipGroupMember m = new WorshipGroupMember();
        m.setClientId(clientId);
        m.setInstrumentId(instrumentId);
        m.setMemberName(memberName);
        m.setRotationOrder(rotationOrder);
        groupMemberRepo.save(m);
        return ResponseEntity.ok(memberMap(m));
    }

    @PutMapping("/members/{id}")
    public ResponseEntity<?> updateMember(@PathVariable Long id,
                                          @RequestBody Map<String, Object> body,
                                          HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipGroupMember> opt = groupMemberForTenant(id, clientId);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        WorshipGroupMember m = opt.get();
        if (body.containsKey("memberName")) m.setMemberName(str(body.get("memberName")));
        if (body.containsKey("rotationOrder")) m.setRotationOrder(intVal(body.get("rotationOrder")));
        groupMemberRepo.save(m);
        return ResponseEntity.ok(memberMap(m));
    }

    @DeleteMapping("/members/{id}")
    public ResponseEntity<?> deleteMember(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipGroupMember> opt = groupMemberForTenant(id, clientId);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        WorshipGroupMember m = opt.get();
        m.setDeleteFlag(true);
        groupMemberRepo.save(m);
        return ResponseEntity.ok(Map.of("success", true));
    }

    // ======================================================================
    // ASSIGNMENTS
    // ======================================================================

    /**
     * Lists assignments.
     *
     * <p>{@code type} (optional, {@code manual} | {@code auto}) restricts the result to
     * one workflow; omitted = every workflow, exactly as before the per-workflow key.
     * {@code includeSkipped} (optional, default {@code false}) includes rows the Manual
     * workflow (or, since 2027-01-02, the Automatic one) has marked skipped; the default hides them so the read-only schedule
     * views (Worship Planning, member portal) never show a skipped date.
     */
    @GetMapping("/assignments")
    public ResponseEntity<?> getAssignments(@RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to,
                                             @RequestParam(required = false) String type,
                                             @RequestParam(required = false, defaultValue = "false") boolean includeSkipped,
                                             HttpServletRequest request) {
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        String workflow = normaliseType(type);
        if (type != null && !type.isBlank() && workflow == null)
            return ResponseEntity.badRequest().body(Map.of("error", "type must be manual or auto."));
        LocalDate fromDate, toDate;
        if (from != null && to != null) {
            fromDate = LocalDate.parse(from);
            toDate   = LocalDate.parse(to);
        } else {
            // Apply a default floor of today - 7 days when no date range is supplied,
            // to avoid loading the entire historical dataset.
            fromDate = LocalDate.now().minusDays(7);
            toDate   = fromDate.plusYears(1);
        }
        List<WorshipAssignment> assignments = workflow == null
                ? assignmentRepo.findByClientIdAndAssignmentDateBetweenAndDeleteFlagFalse(clientId, fromDate, toDate)
                : assignmentRepo.findByClientIdAndAssignmentTypeAndAssignmentDateBetweenAndDeleteFlagFalse(
                        clientId, workflow, fromDate, toDate);
        if (!includeSkipped) {
            assignments = assignments.stream().filter(a -> !a.isSkipped()).collect(Collectors.toList());
        }
        return ResponseEntity.ok(buildAssignmentDetails(assignments));
    }

    @PostMapping("/assignments")
    @Transactional
    public ResponseEntity<?> saveAssignment(@RequestBody Map<String, Object> body,
                                             HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long      groupId  = longVal(body.get("groupId"));
        String    dateStr  = str(body.get("assignmentDate"));
        String    type     = str(body.get("assignmentType"));
        if (groupId == null || dateStr == null)
            return ResponseEntity.badRequest().body(Map.of("error", "groupId and assignmentDate required."));
        if (groupRepo.findByIdAndClientId(groupId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> members = (List<Map<String, Object>>) body.get("members");
        // Validate every instrument before anything is written (the method is transactional
        // but returns, not throws, on a bad id).
        if (members != null) {
            for (Map<String, Object> mMap : members) {
                Long instId = longVal(mMap.get("instrumentId"));
                if (instId != null && instrumentForTenant(instId, clientId).isEmpty())
                    return ResponseEntity.notFound().build();
            }
        }
        LocalDate date = LocalDate.parse(dateStr);
        // The row is keyed by (client, group, date, WORKFLOW): a manual save can only ever
        // create or update the manual row, an automatic save only the automatic row.
        // Absent/unknown type = "manual" — the entity default the API has always applied.
        String workflow = normaliseType(type);
        if (workflow == null) workflow = TYPE_MANUAL;
        WorshipAssignment assignment = assignmentRepo
                .findFirstByClientIdAndGroupIdAndAssignmentDateAndAssignmentTypeAndDeleteFlagFalse(
                        clientId, groupId, date, workflow)
                .orElse(new WorshipAssignment());
        assignment.setClientId(clientId);
        assignment.setGroupId(groupId);
        assignment.setAssignmentDate(date);
        assignment.setAssignmentType(workflow);
        assignment.setDeleteFlag(false);
        // Generate's "skip dates" are stored as skipped. Only for a date that is new: saving an
        // existing date never changes whether it is skipped (that is PUT …/skip).
        if (assignment.getId() == null && Boolean.TRUE.equals(body.get("skipped"))) assignment.setSkipped(true);
        assignmentRepo.save(assignment);
        assignmentMemberRepo.deleteByAssignmentId(assignment.getId());
        if (members != null) {
            for (Map<String, Object> mMap : members) {
                String mName = str(mMap.get("memberName"));
                if (mName == null || mName.isBlank()) continue; // skip empty/null entries
                WorshipAssignmentMember am = new WorshipAssignmentMember();
                am.setClientId(clientId);
                am.setAssignmentId(assignment.getId());
                am.setInstrumentId(longVal(mMap.get("instrumentId")));
                am.setMemberName(mName);
                am.setSortOrder(intVal(mMap.get("sortOrder")));
                assignmentMemberRepo.save(am);
            }
        }
        return ResponseEntity.ok(buildAssignmentDetail(assignment));
    }

    @DeleteMapping("/assignments/{id}")
    public ResponseEntity<?> deleteAssignment(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipAssignment> opt = assignmentRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId))
            return ResponseEntity.notFound().build();
        WorshipAssignment a = opt.get();
        a.setDeleteFlag(true);
        assignmentRepo.save(a);
        return ResponseEntity.ok(Map.of("success", true));
    }

    // ======================================================================
    // SKIP (both workflows) + MANUAL ASSIGNMENT — user-initiated only (no generation, no rotation)
    // ======================================================================

    /**
     * Marks a date skipped or active. Touches ONLY the flag — the assignment's
     * members are never read or written here, so un-skipping restores exactly
     * what was there. Works for both workflows (Automatic since 2027-01-02:
     * its skip used to live in the browser only and could lose people).
     */
    @PutMapping("/assignments/{id}/skip")
    public ResponseEntity<?> setSkipped(@PathVariable Long id,
                                        @RequestBody Map<String, Object> body,
                                        HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipAssignment> opt = assignmentRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId) || opt.get().isDeleteFlag())
            return ResponseEntity.notFound().build();
        WorshipAssignment a = opt.get();
        a.setSkipped(Boolean.TRUE.equals(body.get("skipped")));
        assignmentRepo.save(a);
        return ResponseEntity.ok(buildAssignmentDetail(a));
    }

    /**
     * Creates EMPTY manual schedule rows for a group: every {@code dayOfWeek}
     * (1 = Monday … 7 = Sunday) from {@code startDate} for {@code weeks} weeks.
     *
     * <p>Pure date arithmetic. It assigns nobody, reads no roster, performs no
     * rotation and never touches the automatic workflow's rows or code path —
     * the user fills every cell by hand afterwards. Dates that already have a
     * manual row are left untouched and reported under {@code existing}.
     */
    @PostMapping("/assignments/manual-dates")
    @Transactional
    public ResponseEntity<?> addManualDates(@RequestBody Map<String, Object> body,
                                            HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long    groupId  = longVal(body.get("groupId"));
        String  startStr = str(body.get("startDate"));
        Integer weeks    = intVal(body.get("weeks"));
        Integer dowRaw   = intVal(body.get("dayOfWeek"));
        if (groupId == null || startStr == null || weeks == null || dowRaw == null)
            return ResponseEntity.badRequest().body(Map.of("error", "groupId, startDate, weeks, dayOfWeek required."));
        if (weeks < 1 || weeks > MAX_MANUAL_WEEKS || dowRaw < 1 || dowRaw > 7)
            return ResponseEntity.badRequest().body(Map.of("error",
                    "weeks must be 1-" + MAX_MANUAL_WEEKS + " and dayOfWeek 1-7."));
        if (groupRepo.findByIdAndClientId(groupId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        LocalDate cur = LocalDate.parse(startStr);
        DayOfWeek target = DayOfWeek.of(dowRaw);
        while (cur.getDayOfWeek() != target) cur = cur.plusDays(1);
        List<WorshipAssignment> created  = new ArrayList<>();
        List<String>            existing = new ArrayList<>();
        for (int w = 0; w < weeks; w++, cur = cur.plusWeeks(1)) {
            if (assignmentRepo.findFirstByClientIdAndGroupIdAndAssignmentDateAndAssignmentTypeAndDeleteFlagFalse(
                    clientId, groupId, cur, TYPE_MANUAL).isPresent()) {
                existing.add(cur.toString());
                continue;
            }
            WorshipAssignment a = new WorshipAssignment();
            a.setClientId(clientId);
            a.setGroupId(groupId);
            a.setAssignmentDate(cur);
            a.setAssignmentType(TYPE_MANUAL);
            a.setSkipped(false);
            a.setDeleteFlag(false);
            created.add(assignmentRepo.save(a));            // no members: an empty schedule row
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created",  buildAssignmentDetails(created));
        out.put("existing", existing);
        return ResponseEntity.ok(out);
    }

    // ======================================================================
    // EXTEND SCHEDULE — adds dates AFTER an automatic schedule, never changes one
    // ======================================================================

    /** Shows what {@link #extendSchedule} would add. Writes nothing. */
    @PostMapping("/assignments/extend/preview")
    public ResponseEntity<?> previewExtension(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        try {
            return ResponseEntity.ok(planExtension(clientId, body).toMap());
        } catch (ExtendException e) {
            return e.response();
        }
    }

    /**
     * Adds the previewed dates. INSERT ONLY: no existing assignment or member row is updated or
     * deleted, and all dates are saved together or not at all. {@code lastDate} must be the one the
     * preview showed — when the schedule has changed since, nothing is saved (409 SCHEDULE_CHANGED).
     * Two people extending at the same moment: the partial unique index
     * {@code ux_worship_assignment_active} refuses the second (409, rolled back).
     */
    @PostMapping("/assignments/extend")
    @Transactional
    public ResponseEntity<?> extendSchedule(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Extension plan;
        try {
            plan = planExtension(clientId, body);
            if (!plan.lastDate.toString().equals(str(body.get("lastDate"))))
                throw new ExtendException(409, "SCHEDULE_CHANGED",
                        "This schedule changed after the preview. Nothing was added. Please check the new preview.");
            if (plan.rotation.stream().anyMatch(r -> Boolean.TRUE.equals(r.get("needsStart"))))
                throw new ExtendException(409, "START_ORDER_REQUIRED",
                        "Choose the starting order for each highlighted instrument first.");
            if (plan.rows.isEmpty())
                throw new ExtendException(400, "NO_DATES", "Every date is left out. Keep at least one date.");
        } catch (ExtendException e) {
            return e.response();                         // nothing has been written yet
        }
        List<WorshipAssignment> created = new ArrayList<>();
        for (Map<String, Object> row : plan.rows) {
            WorshipAssignment a = new WorshipAssignment();
            a.setClientId(clientId);
            a.setGroupId(plan.group.getId());
            a.setAssignmentDate((LocalDate) row.get("date"));
            a.setAssignmentType(TYPE_AUTO);
            a.setSkipped(false);
            a.setDeleteFlag(false);
            a = assignmentRepo.save(a);
            created.add(a);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> slots = (List<Map<String, Object>>) row.get("slots");
            for (Map<String, Object> slot : slots) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> people = (List<Map<String, Object>>) slot.get("members");
                for (Map<String, Object> p : people) {
                    WorshipAssignmentMember am = new WorshipAssignmentMember();
                    am.setClientId(clientId);
                    am.setAssignmentId(a.getId());
                    am.setInstrumentId((Long) slot.get("instrumentId"));
                    am.setMemberName((String) p.get("memberName"));
                    am.setSortOrder((Integer) p.get("sortOrder"));
                    assignmentMemberRepo.save(am);
                }
            }
        }
        return ResponseEntity.ok(Map.of("created", buildAssignmentDetails(created)));
    }

    /** A refusal with a code the page can act on and a sentence it can show. */
    private static final class ExtendException extends Exception {
        final int status; final String code;
        ExtendException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
        ResponseEntity<?> response() {
            return ResponseEntity.status(status).body(Map.of("code", code, "error", getMessage()));
        }
    }

    private static final class Extension {
        WorshipGroup group;
        LocalDate lastDate;
        int dayOfWeek;
        final List<Map<String, Object>> rotation = new ArrayList<>();
        final List<Map<String, Object>> rows     = new ArrayList<>();
        final List<String> skippedDates = new ArrayList<>();
        final List<String> warnings     = new ArrayList<>();

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("groupId",      group.getId());
            m.put("groupName",    group.getGroupName());
            m.put("lastDate",     lastDate.toString());
            m.put("dayOfWeek",    dayOfWeek);
            m.put("rotation",     rotation);
            m.put("rows", rows.stream().map(r -> {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("assignmentDate", r.get("date").toString());
                o.put("slots", r.get("slots"));
                return o;
            }).collect(Collectors.toList()));
            m.put("skippedDates", skippedDates);
            m.put("warnings",     warnings);
            return m;
        }
    }

    private static final java.time.format.DateTimeFormatter LONG_DATE =
            java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US);

    /**
     * Reads the saved schedule and works out the new dates. Input: {@code groupId}, {@code weeks} or
     * {@code untilDate}, {@code skipDates[]} (left out; the rotation carries on with the next date, as
     * in Generate) and {@code startOrders} {instrumentId: rotation order} to override where an
     * instrument starts.
     */
    private Extension planExtension(String clientId, Map<String, Object> body) throws ExtendException {
        Long groupId = longVal(body.get("groupId"));
        if (groupId == null) throw new ExtendException(400, "BAD_INPUT", "Choose a group.");
        Extension x = new Extension();
        x.group = groupRepo.findByIdAndClientId(groupId, clientId)
                .filter(g -> !g.isDeleteFlag())
                .orElseThrow(() -> new ExtendException(404, "NOT_FOUND", "That group was not found."));

        List<WorshipAssignment> saved = assignmentRepo
                .findTop60ByClientIdAndGroupIdAndAssignmentTypeAndDeleteFlagFalseOrderByAssignmentDateDesc(
                        clientId, groupId, TYPE_AUTO);
        if (saved.isEmpty())
            throw new ExtendException(409, "NO_SCHEDULE",
                    "This group has no automatic schedule yet. Use Generate to create the first one.");
        x.lastDate  = saved.get(0).getAssignmentDate();
        x.dayOfWeek = x.lastDate.getDayOfWeek().getValue();

        // ── Which dates ────────────────────────────────────────────────────
        LocalDate today = AppClock.today();
        LocalDate first = x.lastDate.plusWeeks(1);
        if (first.isBefore(today)) {
            while (first.isBefore(today)) first = first.plusWeeks(1);
            x.warnings.add("The saved schedule ended on " + x.lastDate.format(LONG_DATE)
                    + ". The new dates start on " + first.format(LONG_DATE) + " and the rotation continues.");
        }
        // The page lists one year of assignments; later dates would be saved but never shown there.
        LocalDate horizon = today.minusDays(7).plusYears(1);
        String untilStr = str(body.get("untilDate"));
        LocalDate until;
        if (untilStr != null && !untilStr.isBlank()) {
            try { until = LocalDate.parse(untilStr); }
            catch (java.time.DateTimeException e) { throw new ExtendException(400, "BAD_INPUT", "Choose a valid end date."); }
            if (until.isBefore(first))
                throw new ExtendException(400, "BAD_INPUT",
                        "The end date must be " + first.format(LONG_DATE) + " or later. That is the next date after this schedule.");
        } else {
            Integer weeks = intVal(body.get("weeks"));
            if (weeks == null || weeks < 1 || weeks > MAX_MANUAL_WEEKS)
                throw new ExtendException(400, "BAD_INPUT", "Enter 1 to " + MAX_MANUAL_WEEKS + " weeks.");
            until = first.plusWeeks(weeks - 1L);
        }
        if (until.isAfter(horizon))
            throw new ExtendException(400, "TOO_FAR",
                    "Schedules can go up to " + horizon.format(LONG_DATE) + ", one year ahead. Choose fewer weeks.");
        Set<String> leaveOut = new HashSet<>();
        if (body.get("skipDates") instanceof Collection<?> c) for (Object o : c) leaveOut.add(String.valueOf(o));
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(until); d = d.plusWeeks(1)) {
            if (leaveOut.contains(d.toString())) x.skippedDates.add(d.toString()); else dates.add(d);
        }

        // ── Where each instrument's rotation is ────────────────────────────
        Map<Long, Map<Long, Set<String>>> shown = new HashMap<>();   // assignment → instrument → names
        for (WorshipAssignmentMember m : assignmentMemberRepo.findByAssignmentIdInOrderBySortOrderAsc(
                saved.stream().map(WorshipAssignment::getId).collect(Collectors.toList()))) {
            if (m.getInstrumentId() == null) continue;
            shown.computeIfAbsent(m.getAssignmentId(), k -> new HashMap<>())
                 .computeIfAbsent(m.getInstrumentId(), k -> new HashSet<>()).add(m.getMemberName());
        }
        Map<?, ?> chosen = body.get("startOrders") instanceof Map<?, ?> c ? c : Map.of();
        List<WorshipInstrument> instruments = instrumentRepo.findByGroupIdAndDeleteFlagFalse(groupId);
        Map<Long, List<List<WorshipGroupMember>>> levelsOf = new LinkedHashMap<>();
        Map<Long, Integer> pointer = new HashMap<>();
        List<String> empty = new ArrayList<>();
        for (WorshipInstrument inst : instruments) {
            List<List<WorshipGroupMember>> levels = WorshipRotation.levels(
                    groupMemberRepo.findByInstrumentIdAndDeleteFlagFalseOrderByRotationOrderAsc(inst.getId()));
            if (levels.isEmpty()) { empty.add(inst.getInstrumentName()); continue; }
            levelsOf.put(inst.getId(), levels);
            // A date left out when generating (skipped, nobody on it) did not use up a turn.
            WorshipRotation.Next next = WorshipRotation.next(levels, saved.stream()
                    .filter(a -> !a.isSkipped() || shown.containsKey(a.getId()))
                    .map(a -> shown.getOrDefault(a.getId(), Map.of()).getOrDefault(inst.getId(), Set.of()))
                    .collect(Collectors.toList()));
            int level = next.clear() ? next.level() : -1;
            Integer wanted = intVal(chosen.get(String.valueOf(inst.getId())));
            if (wanted != null) {
                level = -1;
                for (int l = 0; l < levels.size(); l++)
                    if (wanted.equals(levels.get(l).get(0).getRotationOrder())) level = l;
                if (level < 0)
                    throw new ExtendException(400, "BAD_INPUT",
                            inst.getInstrumentName() + " has no order " + wanted + ". Choose another starting order.");
            }
            pointer.put(inst.getId(), level);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("instrumentId",   inst.getId());
            r.put("instrumentName", inst.getInstrumentName());
            r.put("orders", levels.stream().map(l -> Map.of(
                    "order", l.get(0).getRotationOrder(),
                    "names", l.stream().map(WorshipGroupMember::getMemberName).collect(Collectors.toList())))
                    .collect(Collectors.toList()));
            r.put("startOrder", level < 0 ? null : levels.get(level).get(0).getRotationOrder());
            r.put("needsStart", level < 0);
            x.rotation.add(r);
        }
        if (levelsOf.isEmpty())
            throw new ExtendException(409, "NO_ROTATION",
                    "Nobody in this group has a rotation order. Open Group Setup and give members an order first.");
        if (!empty.isEmpty())
            x.warnings.add(String.join(", ", empty) + (empty.size() == 1 ? " has" : " have")
                    + " nobody with a rotation order, so " + (empty.size() == 1 ? "it" : "they") + " will be left empty.");

        // ── Who serves on each new date ────────────────────────────────────
        Map<String, List<String>> twice = new LinkedHashMap<>();
        for (LocalDate d : dates) {
            List<Map<String, Object>> slots = new ArrayList<>();
            Map<String, String> seen = new HashMap<>();
            for (WorshipInstrument inst : instruments) {
                List<List<WorshipGroupMember>> levels = levelsOf.get(inst.getId());
                int ptr = pointer.getOrDefault(inst.getId(), -1);
                if (levels == null || ptr < 0) continue;
                List<Map<String, Object>> people = WorshipRotation.memberRows(levels.get(ptr % levels.size()));
                pointer.put(inst.getId(), ptr + 1);
                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("instrumentId",   inst.getId());
                slot.put("instrumentName", inst.getInstrumentName());
                slot.put("members",        people);
                slots.add(slot);
                for (Map<String, Object> p : people) {
                    String name = (String) p.get("memberName");
                    String before = seen.putIfAbsent(WorshipRotation.key(name), inst.getInstrumentName());
                    if (before != null && !before.equals(inst.getInstrumentName()))
                        twice.computeIfAbsent(name + " is on both " + before + " and " + inst.getInstrumentName(),
                                k -> new ArrayList<>()).add(shortDate(d));
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", d);
            row.put("slots", slots);
            x.rows.add(row);
        }
        twice.forEach((who, when) -> x.warnings.add(who + " on " + String.join(", ", when) + "."));
        List<String> manual = dates.stream()
                .filter(d -> assignmentRepo.findFirstByClientIdAndGroupIdAndAssignmentDateAndAssignmentTypeAndDeleteFlagFalse(
                        clientId, groupId, d, TYPE_MANUAL).isPresent())
                .map(WorshipPlanningController::shortDate).collect(Collectors.toList());
        if (!manual.isEmpty())
            x.warnings.add("This group also has a manual assignment on " + String.join(", ", manual)
                    + ". Both will appear on Worship Planning.");
        return x;
    }

    private static String shortDate(LocalDate d) {
        return d.format(java.time.format.DateTimeFormatter.ofPattern("MMM d", Locale.US));
    }

    // ======================================================================
    // AUTO-ASSIGN
    // ======================================================================

    @PostMapping("/auto-assign")
    public ResponseEntity<?> autoAssign(@RequestBody Map<String, Object> body,
                                         HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long    groupId  = longVal(body.get("groupId"));
        String  startStr = str(body.get("startDate"));
        Integer weeks    = intVal(body.get("weeks"));
        Integer dowRaw   = intVal(body.get("dayOfWeek"));
        // Optional 1-based starting rotation order (e.g. 2 → begin at Order 2, then 3, 1, 2 …).
        // Defaults to 1 (begin at the lowest order) to preserve the previous behavior.
        Integer startOrderRaw = intVal(body.get("startOrder"));
        int startOrder = (startOrderRaw == null || startOrderRaw < 1) ? 1 : startOrderRaw;
        if (groupId == null || startStr == null || weeks == null || dowRaw == null)
            return ResponseEntity.badRequest().body(Map.of("error", "groupId, startDate, weeks, dayOfWeek required."));
        Optional<WorshipGroup> grp = groupRepo.findById(groupId);
        if (grp.isEmpty() || !grp.get().getClientId().equals(clientId))
            return ResponseEntity.status(403).build();
        List<WorshipInstrument> instruments = instrumentRepo.findByGroupIdAndDeleteFlagFalse(groupId);
        // Only members WITH a rotationOrder participate in auto-assignment.
        // Members whose rotationOrder is null are excluded (available for manual assignment only).
        // Build per-instrument rotation groups: group members by rotationOrder value.
        // Each group (List<WorshipGroupMember>) represents one "rotation level" —
        // all members in a group are assigned together on the same date.
        // Groups are ordered by rotationOrder ascending (1, 2, 3 …).
        Map<Long, List<List<WorshipGroupMember>>> instGroupsMap = new LinkedHashMap<>();
        for (WorshipInstrument inst : instruments) {
            instGroupsMap.put(inst.getId(), WorshipRotation.levels(
                    groupMemberRepo.findByInstrumentIdAndDeleteFlagFalseOrderByRotationOrderAsc(inst.getId())));
        }
        // Pointer per instrument: index into the list of rotation groups (not individuals).
        // Start at (startOrder - 1) so generation begins at the selected order and then
        // continues circularly (the `ptr % groups.size()` in the loop wraps around).
        // Each instrument is offset relative to ITS own number of orders, so groups with
        // fewer orders still wrap correctly.
        Map<Long, Integer> pointers = new HashMap<>();
        for (Long instId : instGroupsMap.keySet()) {
            int size = instGroupsMap.get(instId).size();
            pointers.put(instId, size > 0 ? ((startOrder - 1) % size) : 0);
        }
        LocalDate start  = LocalDate.parse(startStr);
        DayOfWeek target = DayOfWeek.of(dowRaw);
        LocalDate cur    = start;
        while (cur.getDayOfWeek() != target) cur = cur.plusDays(1);
        List<Map<String, Object>> result = new ArrayList<>();
        for (int w = 0; w < weeks; w++) {
            List<Map<String, Object>> slots = new ArrayList<>();
            for (WorshipInstrument inst : instruments) {
                List<List<WorshipGroupMember>> groups = instGroupsMap.get(inst.getId());
                if (groups == null || groups.isEmpty()) continue;
                int ptr = pointers.getOrDefault(inst.getId(), 0);
                // Pick the current rotation group (all members at this rotation level)
                List<WorshipGroupMember> currentGroup = groups.get(ptr % groups.size());
                List<Map<String, Object>> memberRows = WorshipRotation.memberRows(currentGroup);
                // Advance by one group (not one member) for the next week
                pointers.put(inst.getId(), ptr + 1);
                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("instrumentId",   inst.getId());
                slot.put("instrumentName", inst.getInstrumentName());
                slot.put("members",        memberRows);
                slots.add(slot);
            }
            Map<String, Object> asgn = new LinkedHashMap<>();
            asgn.put("groupId",        groupId);
            asgn.put("groupName",      grp.get().getGroupName());
            asgn.put("assignmentDate", cur.toString());
            asgn.put("assignmentType", "auto");
            asgn.put("slots",          slots);
            result.add(asgn);
            cur = cur.plusWeeks(1);
        }
        return ResponseEntity.ok(result);
    }

    // ======================================================================
    // SONGS
    // ======================================================================

    /**
     * Batch songs endpoint for memberHome worship schedule.
     * Returns: { "groupId|date": [ songTitle, ... ], ... }
     * One request per page load instead of N×M individual requests.
     */
    @GetMapping("/songs/batch")
    public ResponseEntity<?> getSongsBatch(@RequestParam List<Long> groupIds,
                                           @RequestParam String from,
                                           @RequestParam String to,
                                           @RequestParam(required = false) String scheduleType,
                                           HttpServletRequest request) {
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        LocalDate fromDate = LocalDate.parse(from);
        LocalDate toDate   = LocalDate.parse(to);
        String schedule = scheduleOf(scheduleType);
        // result map: "groupId|date" → list of song titles (non-headings, ordered)
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Long groupId : groupIds) {
            List<WorshipSong> songs = songRepo
                    .findByClientIdAndGroupIdAndScheduleTypeAndServiceDateBetweenAndDeleteFlagFalseOrderByServiceDateAscSortOrderAsc(
                            clientId, groupId, schedule, fromDate, toDate);
            for (WorshipSong s : songs) {
                if (s.isHeading()) continue;
                String key = groupId + "|" + s.getServiceDate().toString();
                result.computeIfAbsent(key, k -> new ArrayList<>()).add(s.getSongTitle());
            }
        }
        return ResponseEntity.ok(result);
    }

    /**
     * Dated song lists belong to ONE schedule: {@code scheduleType} (optional,
     * {@code auto} | {@code manual}, default {@code auto} = every pre-existing caller).
     * The library ({@code date} absent) is shared and ignores the parameter.
     */
    @GetMapping("/songs")
    public ResponseEntity<?> getSongs(@RequestParam Long groupId,
                                      @RequestParam(required = false) String date,
                                      @RequestParam(required = false) String scheduleType,
                                      HttpServletRequest request) {
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        if (date == null || date.isBlank()) {
            // Return library songs (serviceDate IS NULL)
            List<WorshipSong> songs = songRepo
                    .findByClientIdAndGroupIdAndServiceDateIsNullAndDeleteFlagFalseOrderBySortOrderAsc(clientId, groupId);
            return ResponseEntity.ok(songs.stream().map(this::songMap).collect(Collectors.toList()));
        }
        List<WorshipSong> songs = songRepo
                .findByClientIdAndGroupIdAndServiceDateAndScheduleTypeAndDeleteFlagFalseOrderBySortOrderAsc(
                        clientId, groupId, LocalDate.parse(date), scheduleOf(scheduleType));
        return ResponseEntity.ok(songs.stream().map(this::songMap).collect(Collectors.toList()));
    }

    @PostMapping("/songs")
    public ResponseEntity<?> createSong(@RequestBody Map<String, Object> body,
                                        HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long   groupId = longVal(body.get("groupId"));
        String dateStr = str(body.get("serviceDate"));
        String title   = str(body.get("songTitle"));
        if (groupId == null || title == null || title.isBlank())
            return ResponseEntity.badRequest().body(Map.of("error", "groupId, songTitle required."));
        if (groupRepo.findByIdAndClientId(groupId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        WorshipSong s = new WorshipSong();
        s.setClientId(clientId);
        s.setGroupId(groupId);
        s.setServiceDate(dateStr != null && !dateStr.isBlank() ? LocalDate.parse(dateStr) : null);
        s.setScheduleType(scheduleOf(str(body.get("scheduleType"))));
        s.setHeading(Boolean.TRUE.equals(body.get("isHeading")));
        s.setSongTitle(title);
        s.setSortOrder(intVal(body.get("sortOrder")));
        songRepo.save(s);
        return ResponseEntity.ok(songMap(s));
    }

    @PutMapping("/songs/{id}")
    public ResponseEntity<?> updateSong(@PathVariable Long id,
                                        @RequestBody Map<String, Object> body,
                                        HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipSong> opt = songRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId))
            return ResponseEntity.notFound().build();
        WorshipSong s = opt.get();
        if (body.containsKey("songTitle"))  s.setSongTitle(str(body.get("songTitle")));
        if (body.containsKey("isHeading"))  s.setHeading(Boolean.TRUE.equals(body.get("isHeading")));
        if (body.containsKey("sortOrder"))  s.setSortOrder(intVal(body.get("sortOrder")));
        songRepo.save(s);
        return ResponseEntity.ok(songMap(s));
    }

    @PutMapping("/songs/reorder")
    @Transactional
    public ResponseEntity<?> reorderSongs(@RequestBody List<Map<String, Object>> items,
                                          HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        for (Map<String, Object> item : items) {
            Long id = longVal(item.get("id"));
            Integer sortOrder = intVal(item.get("sortOrder"));
            if (id == null) continue;
            Optional<WorshipSong> opt = songRepo.findById(id);
            if (opt.isEmpty() || !opt.get().getClientId().equals(clientId)) continue;
            WorshipSong s = opt.get();
            if (sortOrder != null) s.setSortOrder(sortOrder);
            songRepo.save(s);
        }
        return ResponseEntity.ok(Map.of("success", true));
    }

    @DeleteMapping("/songs/{id}")
    public ResponseEntity<?> deleteSong(@PathVariable Long id, HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Optional<WorshipSong> opt = songRepo.findById(id);
        if (opt.isEmpty() || !opt.get().getClientId().equals(clientId))
            return ResponseEntity.notFound().build();
        WorshipSong s = opt.get();
        s.setDeleteFlag(true);
        songRepo.save(s);
        return ResponseEntity.ok(Map.of("success", true));
    }

    @PostMapping("/songs/bulk")
    @Transactional
    public ResponseEntity<?> bulkSaveSongs(@RequestBody Map<String, Object> body,
                                           HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        Long   groupId = longVal(body.get("groupId"));
        String dateStr = str(body.get("serviceDate"));
        if (groupId == null || dateStr == null)
            return ResponseEntity.badRequest().body(Map.of("error", "groupId, serviceDate required."));
        if (groupRepo.findByIdAndClientId(groupId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        LocalDate date = LocalDate.parse(dateStr);
        String schedule = scheduleOf(str(body.get("scheduleType")));
        songRepo.deleteByClientIdAndGroupIdAndServiceDateAndScheduleType(clientId, groupId, date, schedule);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("songs");
        List<Map<String, Object>> saved = new ArrayList<>();
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                Map<String, Object> item = items.get(i);
                String title = str(item.get("songTitle"));
                if (title == null || title.isBlank()) continue;
                WorshipSong s = new WorshipSong();
                s.setClientId(clientId);
                s.setGroupId(groupId);
                s.setServiceDate(date);
                s.setScheduleType(schedule);
                s.setHeading(Boolean.TRUE.equals(item.get("isHeading")));
                s.setSongTitle(title);
                s.setSortOrder(i);
                songRepo.save(s);
                saved.add(songMap(s));
            }
        }
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/songs/upload")
    public ResponseEntity<?> uploadSongDoc(@RequestParam Long groupId,
                                           @RequestParam(required = false) String date,
                                           @RequestParam(required = false) String scheduleType,
                                           @RequestParam("file") MultipartFile file,
                                           HttpServletRequest request) {
        ResponseEntity<?> denied = writeDeny(request);
        if (denied != null) return denied;
        String clientId = RoleGuard.clientId(request);
        if (clientId == null) return ResponseEntity.status(401).build();
        if (groupRepo.findByIdAndClientId(groupId, clientId).isEmpty())
            return ResponseEntity.notFound().build();
        String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        List<String> lines = new ArrayList<>();
        try {
            if (filename.endsWith(".docx")) {
                try (XWPFDocument doc = new XWPFDocument(file.getInputStream())) {
                    for (XWPFParagraph p : doc.getParagraphs()) {
                        String t = p.getText().trim();
                        if (!t.isBlank()) lines.add(t);
                    }
                }
            } else if (filename.endsWith(".pdf")) {
                try (PDDocument pdf = Loader.loadPDF(file.getBytes())) {
                    PDFTextStripper stripper = new PDFTextStripper();
                    String text = stripper.getText(pdf);
                    for (String line : text.split("\\r?\\n")) {
                        String t = line.trim();
                        if (!t.isBlank()) lines.add(t);
                    }
                }
            } else {
                String text = new String(file.getBytes());
                for (String line : text.split("\\r?\\n")) {
                    String t = line.trim();
                    if (!t.isBlank()) lines.add(t);
                }
            }
        } catch (IOException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", "Could not read file: " + ex.getMessage()));
        }
        // null date -> library upload (clears and replaces library for this group)
        boolean isLibrary = (date == null || date.isBlank());
        LocalDate serviceDate = isLibrary ? null : LocalDate.parse(date);
        String schedule = scheduleOf(scheduleType);
        if (isLibrary) {
            // Replace the group library entirely
            songRepo.deleteLibraryByClientIdAndGroupId(clientId, groupId);
        }
        List<WorshipSong> existing = isLibrary
                ? songRepo.findByClientIdAndGroupIdAndServiceDateIsNullAndDeleteFlagFalseOrderBySortOrderAsc(clientId, groupId)
                : songRepo.findByClientIdAndGroupIdAndServiceDateAndScheduleTypeAndDeleteFlagFalseOrderBySortOrderAsc(clientId, groupId, serviceDate, schedule);
        int nextOrder = existing.stream()
                .mapToInt(s -> s.getSortOrder() == null ? 0 : s.getSortOrder())
                .max().orElse(-1) + 1;
        for (String line : lines) {
            WorshipSong s = new WorshipSong();
            s.setClientId(clientId);
            s.setGroupId(groupId);
            s.setServiceDate(serviceDate);
            s.setScheduleType(schedule);
            s.setHeading(true);   // All uploaded lines become headings (section names)
            s.setSongTitle(line);
            s.setSortOrder(nextOrder++);
            songRepo.save(s);
        }
        List<WorshipSong> all = isLibrary
                ? songRepo.findByClientIdAndGroupIdAndServiceDateIsNullAndDeleteFlagFalseOrderBySortOrderAsc(clientId, groupId)
                : songRepo.findByClientIdAndGroupIdAndServiceDateAndScheduleTypeAndDeleteFlagFalseOrderBySortOrderAsc(clientId, groupId, serviceDate, schedule);
        return ResponseEntity.ok(all.stream().map(this::songMap).collect(Collectors.toList()));
    }

    private Map<String, Object> songMap(WorshipSong s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id",          s.getId());
        m.put("groupId",     s.getGroupId());
        m.put("serviceDate", s.getServiceDate() != null ? s.getServiceDate().toString() : null);
        m.put("scheduleType", s.getScheduleType());
        m.put("isHeading",   s.isHeading());
        m.put("songTitle",   s.getSongTitle());
        m.put("sortOrder",   s.getSortOrder());
        return m;
    }

    // ======================================================================
    // HELPERS
    // ======================================================================

    /** Workflow / schedule identifiers — part of the assignment key and the song-list key. */
    static final String TYPE_MANUAL = "manual";
    static final String TYPE_AUTO   = "auto";
    /** Upper bound for the Manual "add dates" helper (one year of weekly dates). */
    static final int MAX_MANUAL_WEEKS = 52;

    /** {@code "manual"} / {@code "auto"} (case-insensitive) → canonical value; anything else → null. */
    private static String normaliseType(String type) {
        if (type == null) return null;
        String t = type.trim().toLowerCase(Locale.ROOT);
        return TYPE_MANUAL.equals(t) || TYPE_AUTO.equals(t) ? t : null;
    }

    /** Song-list schedule: {@code manual} only when asked for explicitly; everything else is {@code auto}. */
    private static String scheduleOf(String scheduleType) {
        return TYPE_MANUAL.equals(normaliseType(scheduleType)) ? TYPE_MANUAL : TYPE_AUTO;
    }

    /**
     * Same guard chain as the {@code /worshipPlanning} page route, applied to
     * every write handler. Returns {@code null} when allowed.
     */
    private static ResponseEntity<?> writeDeny(HttpServletRequest request) {
        String deny = RoleGuard.requireAdminOrUser(request);
        if (deny == null) deny = RoleGuard.requirePermission(request, "general.worshipplanning");
        if (deny == null) deny = RoleGuard.requireMemberPermission(request, "member.worship");
        if (deny == null) return null;
        int status = RoleGuard.REDIRECT_LOGIN.equals(deny) ? 401 : 403;
        return ResponseEntity.status(status).body(Map.of("error", "Access denied"));
    }

    /**
     * WorshipInstrument carries no clientId — its tenant is its group's.
     * Empty for an unknown id and for another church's instrument alike.
     */
    private Optional<WorshipInstrument> instrumentForTenant(Long instrumentId, String clientId) {
        if (instrumentId == null) return Optional.empty();
        return instrumentRepo.findById(instrumentId)
                .filter(i -> i.getGroupId() != null
                        && groupRepo.findByIdAndClientId(i.getGroupId(), clientId).isPresent());
    }

    /** WorshipGroupMember → instrument → group → clientId. */
    private Optional<WorshipGroupMember> groupMemberForTenant(Long memberId, String clientId) {
        if (memberId == null) return Optional.empty();
        return groupMemberRepo.findById(memberId)
                .filter(m -> instrumentForTenant(m.getInstrumentId(), clientId).isPresent());
    }

    /**
     * Build group trees for a list of groups using bulk queries — O(3) queries
     * regardless of how many groups/instruments exist, vs. O(1 + N + N×M) before.
     */
    private List<Map<String, Object>> buildGroupTrees(List<WorshipGroup> groups) {
        if (groups.isEmpty()) return new ArrayList<>();
        List<Long> groupIds = groups.stream().map(WorshipGroup::getId).collect(Collectors.toList());
        // 1 query: all instruments for all groups
        List<WorshipInstrument> allInstruments = instrumentRepo.findByGroupIdInAndDeleteFlagFalse(groupIds);
        List<Long> instrumentIds = allInstruments.stream().map(WorshipInstrument::getId).collect(Collectors.toList());
        // 1 query: all members for all instruments
        Map<Long, List<WorshipGroupMember>> membersByInstrument = new HashMap<>();
        if (!instrumentIds.isEmpty()) {
            groupMemberRepo.findByInstrumentIdInAndDeleteFlagFalse(instrumentIds)
                    .forEach(m -> membersByInstrument
                            .computeIfAbsent(m.getInstrumentId(), k -> new ArrayList<>()).add(m));
        }
        // Group instruments by groupId
        Map<Long, List<WorshipInstrument>> instsByGroup = new HashMap<>();
        allInstruments.forEach(i -> instsByGroup
                .computeIfAbsent(i.getGroupId(), k -> new ArrayList<>()).add(i));
        // Assemble result
        List<Map<String, Object>> result = new ArrayList<>();
        for (WorshipGroup g : groups) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id",        g.getId());
            map.put("groupName", g.getGroupName());
            List<WorshipInstrument> instruments = instsByGroup.getOrDefault(g.getId(), List.of());
            List<Map<String, Object>> instList = new ArrayList<>();
            for (WorshipInstrument inst : instruments) {
                Map<String, Object> iMap = new LinkedHashMap<>();
                iMap.put("id",             inst.getId());
                iMap.put("instrumentName", inst.getInstrumentName());
                List<WorshipGroupMember> members = membersByInstrument.getOrDefault(inst.getId(), List.of());
                iMap.put("members", members.stream().map(this::memberMap).collect(Collectors.toList()));
                instList.add(iMap);
            }
            map.put("instruments", instList);
            result.add(map);
        }
        return result;
    }

    /** Convenience wrapper for a single group — delegates to bulk method. */
    private Map<String, Object> buildGroupTree(WorshipGroup g) {
        List<Map<String, Object>> list = buildGroupTrees(List.of(g));
        return list.isEmpty() ? new LinkedHashMap<>() : list.get(0);
    }

    /**
     * Build assignment detail maps for a list of assignments using bulk queries —
     * O(3) queries regardless of how many assignments/instruments exist,
     * vs. O(N×3) before (one group + one memberList + K instrument lookups per assignment).
     */
    private List<Map<String, Object>> buildAssignmentDetails(List<WorshipAssignment> assignments) {
        if (assignments.isEmpty()) return new ArrayList<>();
        // 1 query: all assignment members for all assignments
        List<Long> assignmentIds = assignments.stream().map(WorshipAssignment::getId).collect(Collectors.toList());
        List<WorshipAssignmentMember> allMembers =
                assignmentMemberRepo.findByAssignmentIdInOrderBySortOrderAsc(assignmentIds);
        // Group members by assignmentId
        Map<Long, List<WorshipAssignmentMember>> membersByAssignment = new HashMap<>();
        allMembers.forEach(m -> membersByAssignment
                .computeIfAbsent(m.getAssignmentId(), k -> new ArrayList<>()).add(m));
        // 1 query: all instruments referenced by those members
        Set<Long> instrumentIdSet = allMembers.stream()
                .map(WorshipAssignmentMember::getInstrumentId)
                .collect(Collectors.toSet());
        Map<Long, String> instNames = new HashMap<>();
        if (!instrumentIdSet.isEmpty()) {
            instrumentRepo.findByIdIn(instrumentIdSet)
                    .forEach(i -> instNames.put(i.getId(), i.getInstrumentName()));
        }
        // 1 query: all groups referenced by those assignments
        Set<Long> groupIdSet = assignments.stream()
                .map(WorshipAssignment::getGroupId)
                .collect(Collectors.toSet());
        Map<Long, String> groupNames = new HashMap<>();
        groupRepo.findAllById(groupIdSet)
                .forEach(g -> groupNames.put(g.getId(), g.getGroupName()));
        // Assemble result
        List<Map<String, Object>> result = new ArrayList<>();
        for (WorshipAssignment a : assignments) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id",             a.getId());
            map.put("groupId",        a.getGroupId());
            map.put("assignmentDate", a.getAssignmentDate().toString());
            map.put("assignmentType", a.getAssignmentType());
            map.put("skipped",        a.isSkipped());
            map.put("groupName",      groupNames.getOrDefault(a.getGroupId(), ""));
            List<WorshipAssignmentMember> amList =
                    membersByAssignment.getOrDefault(a.getId(), List.of());
            Map<Long, List<Map<String, Object>>> byInstrument = new LinkedHashMap<>();
            for (WorshipAssignmentMember am : amList) {
                byInstrument.computeIfAbsent(am.getInstrumentId(), k -> new ArrayList<>())
                        .add(Map.of("id", am.getId(), "memberName", am.getMemberName(),
                                    "sortOrder", am.getSortOrder() != null ? am.getSortOrder() : 0));
            }
            List<Map<String, Object>> slots = new ArrayList<>();
            for (Map.Entry<Long, List<Map<String, Object>>> e : byInstrument.entrySet()) {
                Map<String, Object> slot = new LinkedHashMap<>();
                slot.put("instrumentId",   e.getKey());
                slot.put("instrumentName", instNames.getOrDefault(e.getKey(), ""));
                slot.put("members",        e.getValue());
                slots.add(slot);
            }
            map.put("slots", slots);
            result.add(map);
        }
        return result;
    }

    /** Convenience wrapper for a single assignment — delegates to bulk method. */
    private Map<String, Object> buildAssignmentDetail(WorshipAssignment a) {
        List<Map<String, Object>> list = buildAssignmentDetails(List.of(a));
        return list.isEmpty() ? new LinkedHashMap<>() : list.get(0);
    }

    private Map<String, Object> memberMap(WorshipGroupMember m) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id",            m.getId());
        map.put("memberName",    m.getMemberName());
        map.put("rotationOrder", m.getRotationOrder());
        map.put("instrumentId",  m.getInstrumentId());
        return map;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString().trim();
    }

    private static Long longVal(Object o) {
        if (o == null) return null;
        try { return Long.parseLong(o.toString()); } catch (NumberFormatException e) { return null; }
    }

    private static Integer intVal(Object o) {
        if (o == null) return null;
        try { return Integer.parseInt(o.toString()); } catch (NumberFormatException e) { return null; }
    }
}
