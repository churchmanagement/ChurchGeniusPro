package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.ai.audit.AiAuditService;
import com.churchgeniuspro.ai.consent.AiConsentPaths;
import com.churchgeniuspro.hibernate.ChurchEvent;
import com.churchgeniuspro.hibernate.Meeting;
import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.repository.*;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.repository.ChurchEventRepository;
import com.churchgeniuspro.repository.MeetingRepository;
import com.churchgeniuspro.repository.MeetingSkipDateRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.OpenAiVoiceService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.WebPushService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pastor's Corner, Phases C–G (2026-12-02) on a real database (H2, PostgreSQL mode, Hibernate
 * creating pc_* tables): Bible text and checks, the AI assistant's draft-only results and reference
 * verification, scheduling against events / meetings, books, export, insights, meaning search,
 * private documents, preparation reminders and the AI audit / consent wiring.
 */
@DisplayName("Pastor's Corner — Phases C–G")
class PastorsCornerPhasesCGTest {

    static final AtomicInteger DB = new AtomicInteger();
    static final ObjectMapper JSON = new ObjectMapper();

    static final PastorViewer A = new PastorViewer("CHR-1", 1L, "Pastor Anna", false, false);
    static final PastorViewer B = new PastorViewer("CHR-1", 2L, "Pastor Ben", false, false);
    static final PastorViewer B_SHARED = new PastorViewer("CHR-1", 2L, "Pastor Ben", false, true);
    static final PastorViewer OTHER_CHURCH = new PastorViewer("CHR-2", 1L, "Pastor Anna", false, true);

    LocalContainerEntityManagerFactoryBean factory;
    DriverManagerDataSource ds;
    NamedParameterJdbcTemplate jdbc;
    SermonService sermons;
    SermonLibraryService library;
    BibleService bible;
    FakeAi ai;

    /** A stand-in for OpenAI: canned chat answers, word-hash embeddings, captured prompts. */
    static class FakeAi extends OpenAiVoiceService {
        boolean enabled = true;
        String chatReply = "{\"text\":\"Draft\",\"references\":[]}";
        final List<String> prompts = new ArrayList<>();
        int embedCalls;
        @Override public boolean isEnabled() { return enabled; }
        @Override public JsonNode chatJson(String system, String user, double temperature) {
            prompts.add(user);
            try { return JSON.readTree(chatReply); } catch (Exception e) { return null; }
        }
        @Override public float[][] embed(List<String> texts, String model, int dims) {
            embedCalls++;
            if (!enabled) return null;
            float[][] out = new float[texts.size()][dims];
            for (int i = 0; i < texts.size(); i++) {
                for (String w : texts.get(i).toLowerCase(Locale.ROOT).split("[^a-z]+")) {
                    if (w.length() < 4) continue;
                    out[i][Math.floorMod(w.hashCode(), dims)] += 1;
                }
                out[i][0] += 0.01f;
            }
            return out;
        }
    }

    @BeforeEach
    void setUp() {
        ds = new DriverManagerDataSource("jdbc:h2:mem:pastorcg" + DB.incrementAndGet() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(ds);
        factory.setPackagesToScan("com.churchgeniuspro.pastor.entity");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.dialect", "org.hibernate.dialect.H2Dialect"));
        factory.afterPropertiesSet();
        EntityManagerFactory emf = factory.getObject();
        EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(emf);
        JpaRepositoryFactory repos = new JpaRepositoryFactory(em);
        sermons = new SermonService(repos.getRepository(PcSermonRepository.class), repos.getRepository(PcSermonSectionRepository.class),
                repos.getRepository(PcSermonRefRepository.class), repos.getRepository(PcSermonVersionRepository.class),
                repos.getRepository(PcSeriesRepository.class), repos.getRepository(PcTagRepository.class),
                repos.getRepository(PcSermonTagRepository.class), repos.getRepository(PcRecentRepository.class), new JpaTransactionManager(emf));
        jdbc = new NamedParameterJdbcTemplate(ds);
        library = new SermonLibraryService(jdbc, new ConceptCatalog());
        bible = new BibleService(jdbc);
        ai = new FakeAi();
        seedVerses();
    }

    @AfterEach
    void tearDown() { factory.destroy(); }

    /** A handful of real KJV verses and cross-references (the full text is tested separately). */
    void seedVerses() {
        JdbcTemplate j = new JdbcTemplate(ds);
        Object[][] v = {
                {"KJV", 43, 3, 16, "For God so loved the world, that he gave his only begotten Son, that whosoever believeth in him should not perish, but have everlasting life."},
                {"KJV", 43, 3, 17, "For God sent not his Son into the world to condemn the world; but that the world through him might be saved."},
                {"KJV", 43, 4, 10, "Jesus answered and said unto her, If thou knewest the gift of God, and who it is that saith to thee, Give me to drink; thou wouldest have asked of him, and he would have given thee living water."},
                {"KJV", 1, 1, 1, "In the beginning God created the heaven and the earth."},
                {"KJV", 45, 5, 8, "But God commendeth his love toward us, in that, while we were yet sinners, Christ died for us."},
                {"KJV", 42, 15, 20, "And he arose, and came to his father. But when he was yet a great way off, his father saw him, and had compassion, and ran, and fell on his neck, and kissed him."},
                {"WEB", 43, 3, 16, "For God so loved the world, that he gave his one and only Son, that whoever believes in him should not perish, but have eternal life."}
        };
        for (Object[] r : v) j.update("INSERT INTO pc_bible_verse (translation, book_no, chapter, verse, text) VALUES (?,?,?,?,?)", r);
        j.update("INSERT INTO pc_bible_xref (from_book, from_chapter, from_verse, to_book, to_chapter, to_verse_from, to_verse_to, votes) VALUES (43,3,16,45,5,8,8,120)");
    }

    long create(PastorViewer v, String title) { return ((Number) sermons.create(v, Map.of("title", title)).get("id")).longValue(); }

    @SuppressWarnings("unchecked")
    Map<String, Object> saveWith(PastorViewer v, long id, Map<String, String> htmlByKind, Map<String, Object> extra) {
        Map<String, Object> doc = sermons.get(v, id);
        Map<String, Object> b = new LinkedHashMap<>((Map<String, Object>) doc.get("sermon"));
        List<Map<String, Object>> secs = new ArrayList<>();
        for (Map<String, Object> sec : (List<Map<String, Object>>) doc.get("sections")) {
            Map<String, Object> c = new LinkedHashMap<>(sec);
            if (htmlByKind.containsKey(sec.get("kind"))) c.put("html", htmlByKind.get(sec.get("kind")));
            secs.add(c);
        }
        b.put("sections", secs);
        b.put("refs", doc.get("refs"));
        b.put("tags", doc.get("tags"));
        b.putAll(extra);
        return sermons.save(v, id, b, false);
    }

    static int status(Runnable r) {
        try { r.run(); return 200; } catch (PastorException e) { return e.status(); }
    }

    /* ═══ Phase D: Bible ═══════════════════════════════════════════════════ */

    @Test @DisplayName("passages, word search, compare, cross-references and verification come from the stored text")
    @SuppressWarnings("unchecked")
    void bibleQueries() {
        Map<String, Object> p = bible.passage("John 3:16-17", "KJV");
        assertThat(p.get("found")).isEqualTo(true);
        assertThat((List<?>) p.get("verses")).hasSize(2);
        assertThat(bible.text(BibleBooks.parse("John 3:16"), "KJV")).startsWith("For God so loved the world");
        assertThat(bible.passage("John 3:16", "WEB").get("verses").toString()).contains("one and only Son");
        assertThat(status(() -> bible.passage("John 3:16", "NIV"))).isEqualTo(400);
        assertThat(status(() -> bible.passage("Hezekiah 4:2", "KJV"))).isEqualTo(400);

        assertThat(bible.verify(BibleBooks.parse("John 3:16"))).isTrue();
        assertThat(bible.verify(BibleBooks.parse("John 3:16-17"))).isTrue();
        assertThat(bible.verify(BibleBooks.parse("John 3:30"))).isFalse();     // valid shape, not in the text

        Map<String, Object> s = bible.search("living water", "KJV", 10);
        assertThat(((List<Map<String, Object>>) s.get("results"))).extracting(m -> m.get("ref")).containsExactly("John 4:10");
        assertThat(status(() -> bible.search("  ", "KJV", 10))).isEqualTo(400);

        Map<String, Object> c = bible.compare("John 3:16", List.of("KJV", "WEB", "ASV"));
        assertThat((List<?>) c.get("columns")).hasSize(3);

        Map<String, Object> x = bible.xrefs("John 3:16", "KJV");
        List<Map<String, Object>> xs = (List<Map<String, Object>>) x.get("xrefs");
        assertThat(xs).extracting(m -> m.get("ref")).containsExactly("Romans 5:8");
        assertThat((String) xs.get(0).get("text")).contains("God commendeth his love");
        assertThat(x.get("credit")).isEqualTo(BibleService.XREF_CREDIT);
    }

    @Test @DisplayName("verify answers null (cannot check) while the Bible text is not loaded")
    void verifyBeforeLoad() {
        new JdbcTemplate(ds).update("DELETE FROM pc_bible_verse");
        assertThat(bible.verify(BibleBooks.parse("John 3:16"))).isNull();
    }

    @Test @DisplayName("favourite references are private to the login and the church")
    @SuppressWarnings("unchecked")
    void favourites() {
        bible.addFavorite(A, "John 3:16", "KJV", "Christmas Eve");
        assertThat(bible.favorites(A)).extracting(m -> m.get("ref")).containsExactly("John 3:16");
        assertThat(bible.favorites(B)).isEmpty();
        assertThat(bible.favorites(OTHER_CHURCH)).isEmpty();
        long id = (Long) bible.favorites(A).get(0).get("id");
        assertThat(status(() -> bible.removeFavorite(B, id))).isEqualTo(404);
        assertThat(status(() -> bible.removeFavorite(OTHER_CHURCH, id))).isEqualTo(404);
        bible.removeFavorite(A, id);
        assertThat(bible.favorites(A)).isEmpty();
    }

    @Test @DisplayName("the bundled KJV and cross-reference files load completely and verify real references")
    void bundledText() throws Exception {
        JdbcTemplate j = new JdbcTemplate(ds);
        j.update("DELETE FROM pc_bible_verse");
        j.update("DELETE FROM pc_bible_xref");
        BibleTextLoader loader = new BibleTextLoader(j, false);
        loader.loadTranslation("KJV");
        loader.loadXrefs();
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_bible_verse WHERE translation = 'KJV'", Integer.class)).isEqualTo(31102);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_bible_xref", Integer.class)).isGreaterThan(100000);
        assertThat(bible.verify(BibleBooks.parse("Revelation 22:21"))).isTrue();
        assertThat(bible.verify(BibleBooks.parse("Psalm 151:1"))).isFalse();
        assertThat(bible.verify(BibleBooks.parse("Romans 16:28"))).isFalse();
        assertThat(bible.text(BibleBooks.parse("Genesis 1:1"), "KJV")).isEqualTo("In the beginning God created the heaven and the earth.");
        // loading again changes nothing
        loader.loadTranslation("KJV");
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_bible_verse WHERE translation = 'KJV'", Integer.class)).isEqualTo(31102);
    }

    /* ═══ Phase C: AI assistant ════════════════════════════════════════════ */

    SermonAiService aiService() { return new SermonAiService(ai, bible, sermons); }

    @Test @DisplayName("AI drafts: real references kept with stored verse text, invented ones removed, inline ones flagged, HTML escaped")
    @SuppressWarnings("unchecked")
    void aiReferenceVerification() {
        ai.chatReply = "{\"text\":\"Grace runs to us (Luke 15:20).\\n- See John 3:30 too\\n<script>alert(1)</script>\","
                + "\"references\":[{\"ref\":\"John 3:16\",\"why\":\"love\"},{\"ref\":\"Romans 17:1\",\"why\":\"made up\"},{\"ref\":\"Gospel of Thomas 1\"},{\"ref\":\"John 3:16\"}]}";
        Map<String, Object> r = aiService().run(A, "illustration", null, "the prodigal son", "", "");
        List<Map<String, Object>> refs = (List<Map<String, Object>>) r.get("references");
        assertThat(refs).extracting(m -> m.get("ref")).containsExactly("John 3:16");
        assertThat((String) refs.get(0).get("text")).startsWith("For God so loved");
        assertThat((List<String>) r.get("removedReferences")).contains("Romans 17:1", "Gospel of Thomas 1");
        assertThat(r.get("unverifiedInline")).isEqualTo(1);
        assertThat((String) r.get("text")).contains("John 3:30 (reference not verified)").doesNotContain("Luke 15:20 (reference");
        assertThat((String) r.get("html")).doesNotContain("<script").contains("<ul>");
        assertThat(r.get("draft")).isEqualTo(true);
        assertThat((String) r.get("label")).contains("Not Bible text");
    }

    @Test @DisplayName("AI never writes to the sermon and never sees another pastor's private notes")
    void aiPrivacyAndDraftOnly() {
        long id = create(A, "Shared sermon");
        saveWith(A, id, Map.of("NOTES", "<p>SECRET-NOTE</p>", "INTRODUCTION", "<p>Public intro</p>"), Map.of("visibility", "STAFF"));
        Object rv = ((Map<?, ?>) sermons.get(A, id).get("sermon")).get("rowVersion");
        aiService().run(B_SHARED, "summary", id, "", "", "");
        assertThat(ai.prompts.get(ai.prompts.size() - 1)).contains("Public intro").doesNotContain("SECRET-NOTE");
        aiService().run(A, "summary", id, "", "", "");
        assertThat(ai.prompts.get(ai.prompts.size() - 1)).doesNotContain("SECRET-NOTE");   // notes are never sent, even for the owner
        assertThat(((Map<?, ?>) sermons.get(A, id).get("sermon")).get("rowVersion")).isEqualTo(rv);
        assertThat(status(() -> aiService().run(B, "summary", id, "", "", ""))).isEqualTo(404);   // not shared-reader
        assertThat(status(() -> aiService().run(OTHER_CHURCH, "summary", id, "", "", ""))).isEqualTo(404);
    }

    @Test @DisplayName("AI refusals: unknown action, nothing to work on, selection required, AI off, model silent")
    void aiRefusals() {
        SermonAiService s = aiService();
        assertThat(status(() -> s.run(A, "preach-for-me", null, "x", "", ""))).isEqualTo(400);
        assertThat(status(() -> s.run(A, "outline", null, "", "", ""))).isEqualTo(400);
        ai.enabled = false;
        assertThat(status(() -> s.run(A, "outline", null, "grace", "", ""))).isEqualTo(503);
        ai.enabled = true;
        ai.chatReply = "not json";
        assertThat(status(() -> s.run(A, "outline", null, "grace", "", ""))).isEqualTo(502);
        assertThat(SermonAiService.ACTIONS).hasSize(26);
    }

    @Test @DisplayName("Prepare My Sunday Sermon: sections normalised, main passage verified, nothing created")
    @SuppressWarnings("unchecked")
    void prepareSunday() {
        ai.chatReply = "{\"title\":\"The Running Father\",\"subject\":\"Grace\",\"mainRef\":\"Luke 15:20\",\"text\":\"Overview\","
                + "\"sections\":[{\"kind\":\"INTRODUCTION\",\"title\":\"Hook\",\"text\":\"A father waits.\"},{\"kind\":\"SERMONETTE\",\"title\":\"x\",\"text\":\"y\"}],"
                + "\"references\":[{\"ref\":\"Luke 15:20\"}]}";
        int before = new JdbcTemplate(ds).queryForObject("SELECT COUNT(*) FROM pc_sermon", Integer.class);
        Map<String, Object> r = aiService().prepareSunday(A, "Luke 15", 25, "families", "");
        assertThat(r.get("title")).isEqualTo("The Running Father");
        assertThat(r.get("mainRef")).isEqualTo("Luke 15:20");
        assertThat((List<Map<String, Object>>) r.get("sections")).extracting(m -> m.get("kind")).containsExactly("INTRODUCTION", "POINT");
        assertThat(new JdbcTemplate(ds).queryForObject("SELECT COUNT(*) FROM pc_sermon", Integer.class)).isEqualTo(before);
        ai.chatReply = "{\"title\":\"x\",\"mainRef\":\"John 3:40\",\"sections\":[{\"kind\":\"POINT\",\"text\":\"a\"}]}";
        assertThat(aiService().prepareSunday(A, "John 3", null, "", "").get("mainRef")).isEqualTo("");
        assertThat(status(() -> aiService().prepareSunday(A, " ", null, "", ""))).isEqualTo(400);
    }

    @Test @DisplayName("conversation keeps the last 20 turns; voice transcript is organised as a draft")
    void chatAndVoice() {
        List<Map<String, Object>> msgs = new ArrayList<>();
        for (int i = 0; i < 30; i++) msgs.add(Map.of("role", i % 2 == 0 ? "user" : "assistant", "content", "turn" + i));
        aiService().chat(A, msgs, null);
        String prompt = ai.prompts.get(ai.prompts.size() - 1);
        assertThat(prompt).contains("turn29").doesNotContain("turn9\n");
        assertThat(aiService().organizeTranscript(A, "first point grace second point mercy").get("draft")).isEqualTo(true);
        assertThat(status(() -> aiService().organizeTranscript(A, ""))).isEqualTo(400);
    }

    @Test @DisplayName("AI paths are audited (channel SERMON) and ask for the data-sharing notice in the app")
    void auditAndConsentWiring() {
        assertThat(AiAuditService.channelOf("/api/pastor/ai/run")).isEqualTo("SERMON");
        assertThat(AiAuditService.channelOf("/api/pastor/ai/documents/ask")).isEqualTo("SERMON");
        assertThat(AiAuditService.channelOf("/api/pastor/ai-actions")).isNull();
        assertThat(AiAuditService.channelOf("/api/pastor/sermons")).isNull();
        assertThat(AiConsentPaths.requirementFor("/api/pastor/ai/run").type()).isEqualTo(com.churchgeniuspro.ai.consent.AiConsentNotices.Type.ASSISTANT);
        assertThat(AiConsentPaths.requirementFor("/api/pastor/ai/voice/transcribe").type()).isEqualTo(com.churchgeniuspro.ai.consent.AiConsentNotices.Type.VOICE);
        for (String p : List.of("/api/pastor/ai/prepare", "/api/pastor/ai/chat", "/api/pastor/ai/voice/organize", "/api/pastor/ai/meaning-search",
                "/api/pastor/ai/ask-history", "/api/pastor/ai/documents", "/api/pastor/ai/documents/ask")) {
            assertThat(AiConsentPaths.requirementFor(p).kind()).as(p).isEqualTo(AiConsentPaths.Kind.FIXED);
        }
    }

    /* ═══ Phase D: schedule, books, export ═════════════════════════════════ */

    PastorPlanningService planning(ChurchEventRepository ev, MeetingRepository mt) {
        MeetingSkipDateRepository skips = mock(MeetingSkipDateRepository.class);
        when(skips.findByMeetingIdIn(any())).thenReturn(List.of());
        return new PastorPlanningService(jdbc, ev, mt, skips, sermons, bible);
    }

    @Test @DisplayName("scheduling: own sermon only, event/meeting must be this church's and visible, dates checked, row version returned")
    void schedule() {
        ChurchEventRepository ev = mock(ChurchEventRepository.class);
        MeetingRepository mt = mock(MeetingRepository.class);
        ChurchEvent e = new ChurchEvent();
        e.setId(7); e.setAppClientId("CHR-1"); e.setEventName("Easter Service"); e.setEventDate(LocalDate.of(2027, 3, 28));
        ChurchEvent foreign = new ChurchEvent();
        foreign.setId(8); foreign.setAppClientId("CHR-2"); foreign.setEventDate(LocalDate.of(2027, 3, 28));
        when(ev.findByAppClientIdAndDeleteFlagFalseOrderByCreatedDateDesc("CHR-1")).thenReturn(List.of(e));
        when(ev.findByAppClientIdAndDeleteFlagFalseOrderByCreatedDateDesc("CHR-2")).thenReturn(List.of(foreign));
        Meeting m = new Meeting();
        m.setId(3); m.setAppClientId("CHR-1"); m.setOccurrence("One-time"); m.setMeetingDate(LocalDate.of(2027, 4, 4));
        when(mt.findAllActiveByAppUserOrderByDateAsc("CHR-1")).thenReturn(List.of(m));
        PastorPlanningService pl = planning(ev, mt);
        long id = create(A, "Easter");
        long rv0 = ((Number) ((Map<?, ?>) sermons.get(A, id).get("sermon")).get("rowVersion")).longValue();

        Map<String, Object> r = pl.schedule(A, id, Map.of("eventId", 7, "prepDeadline", "2027-03-21"), true, true);
        assertThat(r.get("preachDate")).isEqualTo("2027-03-28");
        assertThat(((Number) r.get("rowVersion")).longValue()).isGreaterThan(rv0);
        Map<?, ?> s = (Map<?, ?>) sermons.get(A, id).get("sermon");
        assertThat(s.get("eventId")).isEqualTo(7L);
        assertThat(s.get("prepDeadline")).isEqualTo("2027-03-21");

        assertThat(status(() -> pl.schedule(A, id, Map.of("eventId", 8), true, true))).isEqualTo(400);
        assertThat(status(() -> pl.schedule(A, id, Map.of("eventId", 7), false, true))).isEqualTo(403);
        assertThat(status(() -> pl.schedule(A, id, Map.of("meetingId", 3, "occurrenceDate", "2027-04-05"), true, true))).isEqualTo(400);
        assertThat(pl.schedule(A, id, Map.of("meetingId", 3, "occurrenceDate", "2027-04-04"), true, true).get("preachDate")).isEqualTo("2027-04-04");
        assertThat(status(() -> pl.schedule(A, id, Map.of("eventId", 7, "meetingId", 3), true, true))).isEqualTo(400);
        assertThat(status(() -> pl.schedule(A, id, Map.of("preachDate", "2027-01-01", "prepDeadline", "2027-02-01"), true, true))).isEqualTo(400);
        assertThat(status(() -> pl.schedule(B, id, Map.of("preachDate", "2027-01-01"), true, true))).isEqualTo(404);
        assertThat(status(() -> pl.schedule(OTHER_CHURCH, id, Map.of("preachDate", "2027-01-01"), true, true))).isEqualTo(404);
        saveWith(A, id, Map.of(), Map.of("visibility", "STAFF"));
        assertThat(status(() -> pl.schedule(B_SHARED, id, Map.of("preachDate", "2027-01-01"), true, true))).isEqualTo(403);
    }

    @Test @DisplayName("calendar lists own and shared sermons; events and meetings only when allowed")
    @SuppressWarnings("unchecked")
    void calendar() {
        ChurchEventRepository ev = mock(ChurchEventRepository.class);
        MeetingRepository mt = mock(MeetingRepository.class);
        ChurchEvent e = new ChurchEvent();
        e.setId(7); e.setAppClientId("CHR-1"); e.setEventName("Easter"); e.setEventDate(LocalDate.of(2027, 3, 28));
        when(ev.findByAppClientIdAndDeleteFlagFalseOrderByCreatedDateDesc("CHR-1")).thenReturn(List.of(e));
        Meeting m = new Meeting();
        m.setId(3); m.setAppClientId("CHR-1"); m.setOccurrence("Weekly"); m.setWeekDays("0"); m.setMeetingDate(LocalDate.of(2027, 3, 7));
        when(mt.findAllActiveByAppUserOrderByDateAsc("CHR-1")).thenReturn(List.of(m));
        PastorPlanningService pl = planning(ev, mt);
        long a = create(A, "Mine");
        saveWith(A, a, Map.of(), Map.of("preachDate", "2027-03-14"));
        long b = create(B, "Ben private");
        saveWith(B, b, Map.of(), Map.of("preachDate", "2027-03-14"));
        Map<String, Object> cal = pl.calendar(A, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), true, true);
        assertThat((List<Map<String, Object>>) cal.get("sermons")).extracting(x -> x.get("title")).containsExactly("Mine");
        List<Map<String, Object>> t = (List<Map<String, Object>>) cal.get("targets");
        assertThat(t).extracting(x -> x.get("kind")).contains("EVENT", "MEETING");
        assertThat(t.stream().filter(x -> "MEETING".equals(x.get("kind"))).count()).isEqualTo(4);   // Sundays 7, 14, 21, 28
        assertThat((List<?>) pl.calendar(A, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), false, false).get("targets")).isEmpty();
        assertThat(status(() -> pl.calendar(A, LocalDate.of(2027, 3, 1), LocalDate.of(2029, 3, 1), true, true))).isEqualTo(400);
    }

    @Test @DisplayName("books, notes and sermon links are private to the login")
    @SuppressWarnings("unchecked")
    void books() {
        PastorPlanningService pl = planning(mock(ChurchEventRepository.class), mock(MeetingRepository.class));
        pl.saveBook(A, null, Map.of("title", "Commentary on Luke", "author", "J. Smith", "link", "https://example.org/luke"));
        assertThat(status(() -> pl.saveBook(A, null, Map.of("title", "x", "link", "javascript:alert(1)")))).isEqualTo(400);
        assertThat(status(() -> pl.saveBook(A, null, Map.of("title", " ")))).isEqualTo(400);
        List<Map<String, Object>> mine = pl.books(A, null);
        assertThat(mine).hasSize(1);
        long bookId = (Long) mine.get(0).get("id");
        assertThat(pl.books(B, null)).isEmpty();
        assertThat(pl.books(OTHER_CHURCH, null)).isEmpty();
        assertThat(status(() -> pl.bookDetail(B, bookId))).isEqualTo(404);
        pl.addNote(A, bookId, Map.of("page", "212", "note", "The father runs."));
        long sermon = create(A, "Luke 15");
        pl.linkBook(A, sermon, bookId, "210-215", true);
        assertThat(pl.sermonBooks(A, sermon)).extracting(m -> m.get("pages")).containsExactly("210-215");
        Map<String, Object> d = pl.bookDetail(A, bookId);
        assertThat((List<?>) d.get("notes")).hasSize(1);
        assertThat((List<?>) d.get("sermons")).hasSize(1);
        long bens = create(B, "Ben's");
        assertThat(status(() -> pl.linkBook(A, bens, bookId, "", true))).isEqualTo(403);
        assertThat(status(() -> pl.linkBook(B, sermon, bookId, "", true))).isEqualTo(404);
        assertThat(pl.books(A, "luke")).hasSize(1);
        assertThat(pl.books(A, "100%")).isEmpty();
        pl.deleteBook(A, bookId);
        assertThat(pl.books(A, null)).isEmpty();
        assertThat(pl.sermonBooks(A, sermon)).isEmpty();
    }

    @Test @DisplayName("export carries verse text from the Bible; a shared reader gets no private notes or books")
    @SuppressWarnings("unchecked")
    void export() {
        PastorPlanningService pl = planning(mock(ChurchEventRepository.class), mock(MeetingRepository.class));
        long id = create(A, "Love");
        Map<String, Object> extra = new HashMap<>();
        extra.put("visibility", "STAFF");
        extra.put("refs", List.of(Map.of("bookNo", 43, "chapter", 3, "verseFrom", 16, "translation", "KJV", "role", "MAIN")));
        saveWith(A, id, Map.of("NOTES", "<p>SECRET</p>"), extra);
        Map<String, Object> mine = pl.exportData(A, id);
        List<Map<String, Object>> refs = (List<Map<String, Object>>) mine.get("refsWithText");
        assertThat((String) refs.get(0).get("text")).startsWith("For God so loved");
        assertThat(mine).containsKey("books");
        Map<String, Object> theirs = pl.exportData(B_SHARED, id);
        assertThat(theirs.toString()).doesNotContain("SECRET");
        assertThat(theirs).doesNotContainKey("books");
        assertThat(status(() -> pl.exportData(B, id))).isEqualTo(404);
    }

    /* ═══ Phase F: insights ════════════════════════════════════════════════ */

    @Test @DisplayName("insights: books, topics, series, repeated illustrations and themes; other logins' private work excluded")
    @SuppressWarnings("unchecked")
    void insights() {
        PastorInsightsService ins = new PastorInsightsService(jdbc, new ConceptCatalog());
        String ill = "<p>A farmer left the gate open every night so his lost dog could find the way home again in the dark.</p>";
        for (String t : List.of("One", "Two")) {
            long id = create(A, t);
            Map<String, Object> extra = new HashMap<>();
            extra.put("refs", List.of(Map.of("bookNo", 42, "chapter", 15, "verseFrom", 20, "translation", "KJV", "role", "MAIN")));
            extra.put("tags", List.of("Grace"));
            extra.put("status", "PREACHED");
            extra.put("preachDate", "2026-0" + (t.equals("One") ? "3" : "4") + "-01");
            Map<String, Object> doc = sermons.get(A, id);
            saveWith(A, id, Map.of("INTRODUCTION", ill), extra);
            Map<String, Object> d2 = sermons.get(A, id);
            List<Map<String, Object>> secs = new ArrayList<>((List<Map<String, Object>>) d2.get("sections"));
            secs.add(Map.of("kind", "ILLUSTRATION", "title", "Story", "html", ill));
            Map<String, Object> b = new LinkedHashMap<>((Map<String, Object>) d2.get("sermon"));
            b.put("sections", secs); b.put("refs", d2.get("refs")); b.put("tags", d2.get("tags"));
            sermons.save(A, id, b, false);
        }
        long ben = create(B, "Ben private Genesis");
        Map<String, Object> e2 = new HashMap<>();
        e2.put("refs", List.of(Map.of("bookNo", 1, "chapter", 1, "verseFrom", 1, "translation", "KJV", "role", "MAIN")));
        saveWith(B, ben, Map.of(), e2);

        Map<String, Object> r = ins.insights(A, "mine", LocalDate.of(2026, 12, 1));
        assertThat(((Map<String, Integer>) r.get("statusCounts")).get("PREACHED")).isEqualTo(2);
        assertThat((List<Map<String, Object>>) r.get("books")).extracting(m -> m.get("book")).containsExactly("Luke");
        assertThat((List<String>) r.get("booksNotYetUsed")).contains("Genesis").hasSize(65);
        assertThat((List<Map<String, Object>>) r.get("passages")).extracting(m -> m.get("ref")).containsExactly("Luke 15:20");
        assertThat((List<Map<String, Object>>) r.get("topics")).extracting(m -> m.get("tag")).containsExactly("Grace");
        assertThat((List<?>) r.get("repeatedIllustrations")).hasSize(1);
        assertThat((List<String>) r.get("themesNotCovered")).isNotEmpty();
        assertThat(r.get("note").toString()).contains("not a measure");
        assertThat((List<?>) ins.insights(B_SHARED, "all", LocalDate.of(2026, 12, 1)).get("books")).hasSize(1);   // only Ben's own (A's are private)
        assertThat(status(() -> ins.insights(A, "everyone"))).isEqualTo(400);
    }

    /* ═══ Phase E: meaning search ══════════════════════════════════════════ */

    SermonEmbeddingService embeddings() {
        SubscriptionService subs = mock(SubscriptionService.class);
        when(subs.isAccountActive(anyString())).thenReturn(true);
        when(subs.isFeatureEnabled(anyString(), anyString())).thenReturn(true);
        return new SermonEmbeddingService(jdbc, ai, subs, library);
    }

    @Test @DisplayName("meaning search finds sermons by idea, only readable ones, and never other logins' notes")
    @SuppressWarnings("unchecked")
    void meaningSearch() {
        SermonEmbeddingService em = embeddings();
        long a1 = create(A, "Running father");
        saveWith(A, a1, Map.of("INTRODUCTION", "<p>The prodigal son comes home and the father forgives everything.</p>"), Map.of());
        long a2 = create(A, "Creation");
        saveWith(A, a2, Map.of("INTRODUCTION", "<p>Heavens earth stars planets oceans mountains.</p>"), Map.of());
        long b1 = create(B, "Ben forgiveness private");
        saveWith(B, b1, Map.of("INTRODUCTION", "<p>The prodigal son forgives father.</p>"), Map.of());
        long b2 = create(B, "Ben shared");
        saveWith(B, b2, Map.of("INTRODUCTION", "<p>Mountains and oceans.</p>", "NOTES", "<p>prodigal forgives father secretly</p>"), Map.of("visibility", "STAFF"));
        em.indexPending();
        Integer dirty = new JdbcTemplate(ds).queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE embedded_at IS NULL", Integer.class);
        assertThat(dirty).isZero();

        Map<String, Object> r = em.search(new PastorViewer("CHR-1", 1L, "Pastor Anna", false, true), "prodigal father forgives", "all", 10);
        List<Map<String, Object>> rs = (List<Map<String, Object>>) r.get("results");
        assertThat(rs).extracting(m -> m.get("title")).first().isEqualTo("Running father");
        assertThat(rs).extracting(m -> m.get("title")).doesNotContain("Ben forgiveness private");
        // Ben's shared sermon matches only through its private NOTES — so it must not rank for Anna's query on those words
        rs.stream().filter(m -> "Ben shared".equals(m.get("title"))).forEach(m -> assertThat(m.get("excerpt").toString()).doesNotContain("secretly"));
        assertThat((List<?>) em.search(OTHER_CHURCH, "prodigal father forgives", "all", 10).get("results")).isEmpty();
        // saving marks the sermon for re-indexing
        saveWith(A, a1, Map.of("INTRODUCTION", "<p>New text</p>"), Map.of());
        assertThat(new JdbcTemplate(ds).queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE embedded_at IS NULL AND id = ?", Integer.class, a1)).isEqualTo(1);
        Map<String, Object> ask = em.askHistory(A, "creation heavens earth");
        assertThat(ask.get("answer").toString()).startsWith("Yes");
        ai.enabled = false;
        assertThat(em.search(A, "forgiveness", "all", 10).get("fallback")).isEqualTo(true);
    }

    @Test @DisplayName("embedding bytes round-trip; cosine and text splitting behave")
    void vectors() {
        float[] v = {1.5f, -2f, 0f, 3.25f};
        assertThat(SermonEmbeddingService.fromBytes(SermonEmbeddingService.toBytes(v))).containsExactly(v);
        assertThat(SermonEmbeddingService.cosine(v, v)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(SermonEmbeddingService.fromBytes(new byte[3])).isNull();
        String longText = "Sentence one is here. ".repeat(200);
        assertThat(SermonEmbeddingService.splitTo(longText, 500)).allMatch(s -> s.length() <= 500).hasSizeGreaterThan(5);
    }

    /* ═══ Phase G: documents ═══════════════════════════════════════════════ */

    @Test @DisplayName("documents: rights and type checked, private to the login, cited answers, delete removes chunks")
    @SuppressWarnings("unchecked")
    void documents() {
        PastorDocumentService docs = new PastorDocumentService(jdbc, ai);
        byte[] txt = ("Chapter one. The older brother stayed home and was angry at the feast. ".repeat(20)
                + "Chapter two. The shepherd leaves ninety nine sheep to find the one.").getBytes(StandardCharsets.UTF_8);
        assertThat(status(() -> docs.upload(A, "Luke notes", "luke.txt", "text/plain", txt, false))).isEqualTo(400);
        assertThat(status(() -> docs.upload(A, "Bad", "virus.exe", "application/octet-stream", txt, true))).isEqualTo(400);
        assertThat(status(() -> docs.upload(A, "Big", "big.txt", "text/plain", new byte[(int) PastorDocumentService.MAX_BYTES + 1], true))).isEqualTo(400);
        Map<String, Object> up = docs.upload(A, "Luke notes", "luke.txt", "text/plain", txt, true);
        assertThat(up.get("meaningSearch")).isEqualTo(true);
        assertThat(docs.list(A)).hasSize(1);
        assertThat(docs.list(B)).isEmpty();
        assertThat(docs.list(OTHER_CHURCH)).isEmpty();

        ai.chatReply = "{\"answer\":\"He was angry at the feast [1].\"}";
        Map<String, Object> ans = docs.ask(A, "Why was the older brother angry at the feast?", List.of());
        assertThat(ans.get("answer").toString()).contains("[1]");
        List<Map<String, Object>> src = (List<Map<String, Object>>) ans.get("sources");
        assertThat(src).isNotEmpty();
        assertThat(src.get(0).get("title")).isEqualTo("Luke notes");
        assertThat(ai.prompts.get(ai.prompts.size() - 1)).contains("older brother");
        assertThat((List<?>) docs.ask(B, "older brother angry feast", List.of()).get("sources")).isEmpty();

        ai.enabled = false;
        Map<String, Object> fb = docs.ask(A, "older brother angry feast", List.of());
        assertThat(fb.get("fallback")).isEqualTo(true);
        assertThat((List<?>) fb.get("sources")).isNotEmpty();

        long docId = ((Number) up.get("id")).longValue();
        assertThat(status(() -> docs.delete(B, docId))).isEqualTo(404);
        docs.delete(A, docId);
        assertThat(docs.list(A)).isEmpty();
        assertThat(new JdbcTemplate(ds).queryForObject("SELECT COUNT(*) FROM pc_chunk WHERE source_kind = 'DOCUMENT'", Integer.class)).isZero();
    }

    /* ═══ Phase D: preparation reminders ═══════════════════════════════════ */

    @Test @DisplayName("prep reminders: Draft sermons 3/1/0 days before the deadline, once, to the owning pastor")
    void reminders() throws Exception {
        JdbcTemplate j = new JdbcTemplate(ds);
        j.execute("CREATE TABLE signup (id INTEGER PRIMARY KEY, client_id VARCHAR(100), username VARCHAR(200), church BOOLEAN, deleted BOOLEAN)");
        j.execute("CREATE TABLE app_user (user_id VARCHAR(100), client_id VARCHAR(100), email VARCHAR(200))");
        j.execute("CREATE TABLE service_client (client_id VARCHAR(100), email VARCHAR(200))");
        j.update("INSERT INTO signup VALUES (1, 'USR-anna', 'anna', false, false)");
        j.update("INSERT INTO app_user VALUES ('USR-anna', 'CHR-1', 'anna@example.org')");
        LocalDate today = LocalDate.of(2027, 3, 18);
        long due3 = create(A, "Due in three days");
        saveWith(A, due3, Map.of(), Map.of("prepDeadline", "2027-03-21", "preachDate", "2027-03-28"));
        long due2 = create(A, "Due in two days");
        saveWith(A, due2, Map.of(), Map.of("prepDeadline", "2027-03-20"));
        long ready = create(A, "Ready already");
        saveWith(A, ready, Map.of(), Map.of("prepDeadline", "2027-03-19", "status", "READY"));

        ReminderSentLogRepository log = mock(ReminderSentLogRepository.class);
        when(log.saveAndFlush(any(ReminderSentLog.class))).thenAnswer(i -> i.getArgument(0));
        EmailService email = mock(EmailService.class);
        WebPushService push = mock(WebPushService.class);
        SubscriptionService subs = mock(SubscriptionService.class);
        when(subs.isAccountActive("CHR-1")).thenReturn(true);
        when(subs.isFeatureEnabled("CHR-1", "pastorsCorner")).thenReturn(true);
        PastorReminderScheduler sch = new PastorReminderScheduler(jdbc, log, email, push, subs);
        assertThat(sch.runFor(today)).isEqualTo(1);
        verify(email).sendOrgEmailOrThrow(eq("anna@example.org"), contains("Due in three days"), anyString(), eq("CHR-1"));
        verify(push).logAndSendToUser(eq("USR-anna"), eq("CHR-1"), eq("staff"), anyString(), anyString(), contains("/pastorsCorner/sermon?id=" + due3), anyString());

        when(log.existsByAppClientIdAndReminderTypeAndReferenceKeyAndSentDate(any(), any(), any(), any())).thenReturn(true);
        assertThat(sch.runFor(today)).isZero();                                           // already sent today

        when(log.existsByAppClientIdAndReminderTypeAndReferenceKeyAndSentDate(any(), any(), any(), any())).thenReturn(false);
        when(subs.isFeatureEnabled("CHR-1", "pastorsCorner")).thenReturn(false);
        assertThat(sch.runFor(today)).isZero();                                           // plan without Pastor's Corner
        assertThat(PastorReminderScheduler.body("<b>x</b>", today, null, "/u")).doesNotContain("<b>x</b>");
    }
}
