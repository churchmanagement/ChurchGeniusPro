package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.service.BibleService;
import com.churchgeniuspro.pastor.service.PastorPlanningService;
import com.churchgeniuspro.pastor.service.SermonService;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * Pastor's Corner sample data for trial and demo churches (2026-12-02).
 *
 * <p>What it adds to a {@code TRIAL-}/{@code DEMO-} tenant that has no sermons yet:
 * <ul>
 *   <li>Pastor's Corner switched on for the church's SuperAdmin and Admin staff logins (the
 *       section is opt-in). A login whose permissions already say anything about Pastor's
 *       Corner — on or off — is left exactly as it is; every other saved permission is kept.</li>
 *   <li>Four sermons owned by the first SuperAdmin login (two preached, one ready for next
 *       Sunday with a preparation deadline, one private draft), three of them shared with church
 *       staff, a series, tags, Bible references, two favourite references and two books with notes.
 *       The texts are original sample wording written for ChurchGeniusPro; the books are fictional.</li>
 * </ul>
 *
 * <p>Idempotent: nothing is added when the church already has a sermon. Every row carries the
 * tenant's id. Never runs for a regular church (callers pass trial/demo ids only, and this class
 * refuses anything else).
 */
@Component
public class PastorDemoSeeder {

    private static final Logger log = LoggerFactory.getLogger(PastorDemoSeeder.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    static final Set<String> GRANT_ROLES = Set.of("SuperAdmin", "Admin");

    private final AppUserRepository users;
    private final UserPermissionsRepository permissions;
    private final LoginRepository logins;
    private final SermonService sermons;
    private final PastorPlanningService planning;
    private final BibleService bible;
    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager em;

    public PastorDemoSeeder(AppUserRepository users, UserPermissionsRepository permissions, LoginRepository logins,
                            SermonService sermons, PastorPlanningService planning, BibleService bible, NamedParameterJdbcTemplate jdbc) {
        this.users = users;
        this.permissions = permissions;
        this.logins = logins;
        this.sermons = sermons;
        this.planning = planning;
        this.bible = bible;
        this.jdbc = jdbc;
    }

    /** Flush pending saves, but only inside a transaction: the Service Admin Preview
     *  runs without one, and flush() there throws TransactionRequiredException. */
    void flush() {
        if (em != null && org.springframework.transaction.support.TransactionSynchronizationManager
                .isActualTransactionActive()) em.flush();
    }

    public boolean hasSermons(String clientId) {
        flush();
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE app_client_id = :c", Map.of("c", clientId), Integer.class);
        return n != null && n > 0;
    }

    /** Whether {@link #seed} would add anything: no sermons yet and a SuperAdmin login to own them. */
    public boolean wouldFill(String clientId) {
        try {
            return TestDataService.isManagedTenant(clientId) && !hasSermons(clientId) && owner(clientId) != null;
        } catch (RuntimeException e) {
            log.warn("[PastorDemo] preview check failed for {}: {}", clientId, e.getClass().getSimpleName());
            return false;
        }
    }

    /** @return number of sermons created (0 when skipped) */
    public int seed(String clientId, LocalDate today) {
        if (!TestDataService.isManagedTenant(clientId)) throw new IllegalArgumentException("Only trial/demo churches get sample sermons: " + clientId);
        int granted = grantAccess(clientId);
        if (hasSermons(clientId)) return 0;
        Owner o = owner(clientId);
        if (o == null) { log.info("PastorDemoSeeder: {} has no SuperAdmin login — no sample sermons", clientId); return 0; }
        PastorViewer v = new PastorViewer(clientId, o.loginId, o.name, false, true);

        LocalDate sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        Long series = id(sermons.saveSeries(v, null, Map.of("name", "Grace Found", "description",
                "Four weeks in the stories Jesus told about lost things being found.",
                "startDate", sunday.minusWeeks(3).toString(), "endDate", sunday.plusWeeks(1).toString())).get("id"));

        String sharedIllustration = "<p>A farmer left the porch light on every night for a year after his son moved away. "
                + "Neighbours asked why he wasted the electricity. He said: so that if my boy ever comes home in the dark, he will know the door is open.</p>";

        long s1 = sermon(v, "The Father Who Runs", "Grace", "Luke 15:11-32", "PREACHED", "STAFF", sunday.minusWeeks(3), null, series, 32,
                List.of("Grace", "Forgiveness"),
                List.of(ref(42, 15, 11, 32, "MAIN"), ref(42, 15, 20, 20, "SUPPORTING"), ref(45, 5, 8, 8, "SUPPORTING")),
                new String[][]{
                        {"INTRODUCTION", "Two sons, one father", "<p>Every family has a story about someone who left. Jesus tells one about a son who took his share early and a father who never stopped watching the road.</p>"},
                        {"POINT", "We wander", "<p>The younger son wanted the gifts without the giver. Distance did not make him free; it made him hungry.</p>"},
                        {"POINT", "He watches", "<p>“While he was yet a great way off, his father saw him.” The father was looking before the son was sorry.</p>"},
                        {"ILLUSTRATION", "The porch light", sharedIllustration},
                        {"POINT", "He runs", "<p>In that culture an older man did not run. The father lets go of his dignity so that his son does not have to carry his shame.</p>"},
                        {"APPLICATION", "Come home this week", "<ul><li>Name the “far country” you drift toward.</li><li>Take one step home: a prayer, a phone call, a returned seat at church.</li></ul>"},
                        {"CONCLUSION", "The robe, the ring, the feast", "<p>Grace does not put us on probation. It puts a ring on our finger and calls for a party.</p>"},
                        {"PRAYER", "Closing prayer", "<p>Father, thank you for running toward us. Help us come home. Amen.</p>"},
                        {"NOTES", "My private notes", "<p>Tell the story slowly. Pause after “he ran”. Ask the worship team for “Come Ye Sinners” as the response song.</p>"}});

        long s2 = sermon(v, "Bread for the Journey", "Provision", "John 6:35", "PREACHED", "STAFF", sunday.minusWeeks(1), null, series, 28,
                List.of("Provision", "Faith"),
                List.of(ref(43, 6, 35, 35, "MAIN"), ref(2, 16, 4, 4, "SUPPORTING")),
                new String[][]{
                        {"INTRODUCTION", "What are you hungry for?", "<p>The crowd followed Jesus for another free meal. He offered them something better: himself.</p>"},
                        {"POINT", "Manna in the morning", "<p>Israel gathered bread one day at a time. God's provision is daily, not stockpiled.</p>"},
                        {"POINT", "The bread of life", "<p>Jesus does not just give bread; he is the bread. He satisfies the hunger beneath our hungers.</p>"},
                        {"ILLUSTRATION", "The porch light", sharedIllustration},
                        {"APPLICATION", "Daily bread", "<p>Start each day this week with five minutes in John 6 before your phone.</p>"},
                        {"CONCLUSION", "Come and eat", "<p>The invitation is open: come to him and never hunger.</p>"},
                        {"NOTES", "My private notes", "<p>Bring a loaf of bread as a visual. Communion follows this sermon.</p>"}});

        long s3 = sermon(v, "Living Water", "Satisfaction", "John 4:10", "READY", "STAFF", sunday, sunday.minusDays(3), series, 30,
                List.of("Grace", "Evangelism"),
                List.of(ref(43, 4, 10, 10, "MAIN"), ref(43, 4, 13, 14, "SUPPORTING")),
                new String[][]{
                        {"INTRODUCTION", "A well at noon", "<p>She came at the hottest hour so that no one would see her. Jesus was already there.</p>"},
                        {"POINT", "He crosses the lines", "<p>A Jewish teacher speaking with a Samaritan woman broke three rules before he asked for a drink.</p>"},
                        {"POINT", "He offers a gift", "<p>“If thou knewest the gift of God.” The water he gives becomes a spring inside us.</p>"},
                        {"APPLICATION", "Who is at your well?", "<p>Think of one person others avoid. Offer them a conversation this week.</p>"},
                        {"CONCLUSION", "Leave the jar", "<p>She left her water jar and ran to tell the town. Joy makes us messengers.</p>"},
                        {"NOTES", "My private notes", "<p>Check the John 4:13-14 slide. Ask Sarah to share her testimony (2 minutes).</p>"}});

        long s4 = sermon(v, "Hope That Holds", "Hope", "Romans 5:1-8", "DRAFT", "PRIVATE", sunday.plusWeeks(2), sunday.plusWeeks(1), null, 30,
                List.of("Hope"),
                List.of(ref(45, 5, 1, 8, "MAIN")),
                new String[][]{
                        {"INTRODUCTION", "", "<p>Start with a question: what are you hoping will change this year?</p>"},
                        {"POINT", "Peace with God", "<p>Justified by faith — the war is over.</p>"},
                        {"POINT", "", ""},
                        {"CONCLUSION", "", ""},
                        {"NOTES", "My private notes", "<p>Draft — try the ✨ AI tab for an illustration and a conclusion.</p>"}});

        flush();
        bible.addFavorite(v, "John 3:16", "KJV", "For the Christmas Eve service");
        bible.addFavorite(v, "Psalm 23:1", "KJV", "Hospital visits");
        planning.saveBook(v, null, Map.of("title", "Walking Through Luke (sample book)", "author", "A. N. Example",
                "category", "Commentary — Luke", "notes", "A fictional book added as sample data. Replace it with your own library."));
        planning.saveBook(v, null, Map.of("title", "Preaching Stories That Stick (sample book)", "author", "J. Sample",
                "category", "Preaching", "notes", "Fictional sample book."));
        List<Map<String, Object>> books = planning.books(v, null);
        for (Map<String, Object> b : books) {
            long bookId = ((Number) b.get("id")).longValue();
            if (String.valueOf(b.get("title")).startsWith("Walking")) {
                planning.addNote(v, bookId, Map.of("page", "212", "note", "The father's running would have shamed him in the village — he takes the shame himself."));
                planning.linkBook(v, s1, bookId, "210-215", true);
            } else {
                planning.addNote(v, bookId, Map.of("page", "45", "note", "Tell one story per point; land it in the listener's own week."));
                planning.linkBook(v, s2, bookId, "40-48", true);
            }
        }
        log.info("PastorDemoSeeder: {} → 4 sample sermons for login {}, access granted to {} login(s)", clientId, o.loginId, granted);
        return 4;
    }

    record Owner(long loginId, String name) {}

    /** The first enabled SuperAdmin staff login with an active sign-in. */
    Owner owner(String clientId) {
        List<AppUser> list = users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(clientId);
        for (AppUser u : list) {
            if (!"SuperAdmin".equals(u.getRole()) || !u.isEnabled()) continue;
            Optional<SignUp> su = logins.findActiveSignupByUserId(u.getUserId());
            if (su.isPresent()) {
                String name = ((u.getFirstName() == null ? "" : u.getFirstName()) + " " + (u.getLastName() == null ? "" : u.getLastName())).trim();
                return new Owner(su.get().getId().longValue(), name.isEmpty() ? "Pastor" : name);
            }
        }
        return null;
    }

    /**
     * Turns Pastor's Corner on for the tenant's SuperAdmin / Admin logins whose permissions say
     * nothing about it yet. Keeps every other saved permission; an Admin with nothing saved starts
     * from the Admin role defaults (what the Permissions screen would show).
     */
    int grantAccess(String clientId) {
        int n = 0;
        for (AppUser u : users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(clientId)) {
            if (!GRANT_ROLES.contains(u.getRole())) continue;
            UserPermissions row = permissions.findByAppUserId(u.getId()).orElse(null);
            String saved = row != null && row.getPermissions() != null ? row.getPermissions() : u.getPrivileges();
            String base = com.churchgeniuspro.util.RolePermissionDefaults.effective(u.getRole(), saved);
            Map<String, Object> map;
            try {
                map = base == null || base.isBlank() || "null".equals(base) ? new LinkedHashMap<>()
                        : new LinkedHashMap<>(JSON.readValue(base, new TypeReference<Map<String, Object>>() {}));
            } catch (Exception e) {
                continue;                                   // unreadable map: leave this login alone
            }
            boolean nothingSaved = saved == null || saved.isBlank() || "null".equals(saved);
            if (!nothingSaved && map.containsKey(PastorAccess.SECTION)) continue;   // an explicit choice already exists
            map.put(PastorAccess.SECTION, true);
            for (String k : PastorAccess.SUB_KEYS) map.put(k, true);
            String json;
            try { json = JSON.writeValueAsString(map); } catch (Exception e) { continue; }
            if (row == null) {
                row = new UserPermissions();
                row.setClientId(clientId);
                row.setAppUserId(u.getId());
            }
            row.setPermissions(json);
            permissions.save(row);
            n++;
        }
        return n;
    }

    private long sermon(PastorViewer v, String title, String subject, String mainRef, String status, String visibility,
                        LocalDate preach, LocalDate deadline, Long series, int minutes, List<String> tags,
                        List<Map<String, Object>> refs, String[][] sections) {
        long id = id(sermons.create(v, Map.of("title", title, "subject", subject, "mainRef", mainRef, "template", "blank")).get("id"));
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) sermons.get(v, id).get("sermon");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rowVersion", s.get("rowVersion"));
        body.put("title", title);
        body.put("subject", subject);
        body.put("mainRef", mainRef);
        body.put("status", status);
        body.put("visibility", visibility);
        body.put("preachDate", preach == null ? null : preach.toString());
        body.put("prepDeadline", deadline == null ? null : deadline.toString());
        body.put("preacherName", v.name());
        body.put("seriesId", series);
        body.put("estMinutes", minutes);
        body.put("tags", tags);
        body.put("refs", refs);
        List<Map<String, Object>> secs = new ArrayList<>();
        for (String[] x : sections) secs.add(Map.of("kind", x[0], "title", x[1], "html", x[2]));
        body.put("sections", secs);
        sermons.save(v, id, body, false);
        return id;
    }

    private static Map<String, Object> ref(int book, int ch, int from, int to, String role) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bookNo", book);
        m.put("chapter", ch);
        m.put("verseFrom", from);
        m.put("verseTo", to == from ? null : to);
        m.put("translation", "KJV");
        m.put("role", role);
        return m;
    }

    private static long id(Object o) { return ((Number) o).longValue(); }
}
