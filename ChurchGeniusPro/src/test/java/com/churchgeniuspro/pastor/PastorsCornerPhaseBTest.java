package com.churchgeniuspro.pastor;

import com.churchgeniuspro.pastor.controller.PastorSermonController;
import com.churchgeniuspro.pastor.repository.PcRecentRepository;
import com.churchgeniuspro.pastor.repository.PcSeriesRepository;
import com.churchgeniuspro.pastor.repository.PcSermonRefRepository;
import com.churchgeniuspro.pastor.repository.PcSermonRepository;
import com.churchgeniuspro.pastor.repository.PcSermonSectionRepository;
import com.churchgeniuspro.pastor.repository.PcSermonTagRepository;
import com.churchgeniuspro.pastor.repository.PcSermonVersionRepository;
import com.churchgeniuspro.pastor.repository.PcTagRepository;
import com.churchgeniuspro.pastor.service.ConceptCatalog;
import com.churchgeniuspro.pastor.service.SermonLibraryService;
import com.churchgeniuspro.pastor.service.SermonService;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.SermonHtmlSanitizer;
import com.churchgeniuspro.pastor.util.TextStem;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pastor's Corner, Phase B (2026-12-02): sermon editor and library on a real database (H2 in
 * PostgreSQL mode, Hibernate creating the pc_* tables from the entities): privacy between logins
 * and churches, shared sermons without private notes, stale-save refusal, versions, archive /
 * delete, duplicate, sanitising, and keyword / concept / reference search.
 */
@DisplayName("Pastor's Corner — Phase B (sermon editor and library)")
class PastorsCornerPhaseBTest {

    static final AtomicInteger DB = new AtomicInteger();

    LocalContainerEntityManagerFactoryBean factory;
    SermonService svc;
    SermonLibraryService lib;

    static final PastorViewer A = new PastorViewer("CHR-1", 1L, "Pastor Anna", false, false);
    static final PastorViewer B = new PastorViewer("CHR-1", 2L, "Pastor Ben", false, false);
    static final PastorViewer B_SHARED = new PastorViewer("CHR-1", 2L, "Pastor Ben", false, true);
    static final PastorViewer CHURCH = new PastorViewer("CHR-1", 99L, "Grace Church", true, true);
    static final PastorViewer OTHER_CHURCH = new PastorViewer("CHR-2", 1L, "Pastor Anna", false, true);

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pastorb" + DB.incrementAndGet() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(ds);
        factory.setPackagesToScan("com.churchgeniuspro.pastor.entity");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        Map<String, Object> props = new HashMap<>();
        props.put("hibernate.hbm2ddl.auto", "create-drop");
        props.put("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
        factory.setJpaPropertyMap(props);
        factory.afterPropertiesSet();
        EntityManagerFactory emf = factory.getObject();
        EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(emf);
        JpaRepositoryFactory repos = new JpaRepositoryFactory(em);
        JpaTransactionManager tm = new JpaTransactionManager(emf);
        svc = new SermonService(repos.getRepository(PcSermonRepository.class), repos.getRepository(PcSermonSectionRepository.class),
                repos.getRepository(PcSermonRefRepository.class), repos.getRepository(PcSermonVersionRepository.class),
                repos.getRepository(PcSeriesRepository.class), repos.getRepository(PcTagRepository.class),
                repos.getRepository(PcSermonTagRepository.class), repos.getRepository(PcRecentRepository.class), tm);
        lib = new SermonLibraryService(new NamedParameterJdbcTemplate(ds), new ConceptCatalog());
    }

    @AfterEach
    void tearDown() {
        factory.destroy();
    }

    /* ── helpers ─────────────────────────────────────────────────────────── */

    long create(PastorViewer v, String title) {
        return ((Number) svc.create(v, Map.of("title", title)).get("id")).longValue();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> doc(PastorViewer v, long id) {
        return svc.get(v, id);
    }

    /** A save body built from what the editor loaded, with section texts replaced by kind. */
    @SuppressWarnings("unchecked")
    Map<String, Object> body(Map<String, Object> doc, Map<String, String> htmlByKind) {
        Map<String, Object> s = (Map<String, Object>) doc.get("sermon");
        Map<String, Object> b = new LinkedHashMap<>(s);
        List<Map<String, Object>> secs = new ArrayList<>();
        for (Map<String, Object> sec : (List<Map<String, Object>>) doc.get("sections")) {
            Map<String, Object> c = new LinkedHashMap<>(sec);
            if (htmlByKind.containsKey(sec.get("kind"))) c.put("html", htmlByKind.get(sec.get("kind")));
            secs.add(c);
        }
        b.put("sections", secs);
        b.put("refs", doc.get("refs"));
        b.put("tags", doc.get("tags"));
        return b;
    }

    Map<String, Object> saveWith(PastorViewer v, long id, Map<String, String> htmlByKind, Map<String, Object> extra) {
        Map<String, Object> b = body(doc(v, id), htmlByKind);
        b.putAll(extra);
        return svc.save(v, id, b, false);
    }

    static int status(Runnable r) {
        try { r.run(); return 200; } catch (PastorException e) { return e.status(); }
    }

    @SuppressWarnings("unchecked")
    static List<String> kinds(Map<String, Object> doc) {
        return ((List<Map<String, Object>>) doc.get("sections")).stream().map(s -> (String) s.get("kind")).toList();
    }

    @SuppressWarnings("unchecked")
    static List<Long> ids(Map<String, Object> list) {
        return ((List<Map<String, Object>>) list.get("rows")).stream().map(r -> (Long) r.get("id")).toList();
    }

    @SuppressWarnings("unchecked")
    static List<Long> hits(Map<String, Object> search) {
        return ((List<Map<String, Object>>) search.get("results")).stream().map(r -> ((Number) r.get("id")).longValue()).toList();
    }

    /* ── tests ───────────────────────────────────────────────────────────── */

    @Test @DisplayName("each login's sermons are private: another pastor, another church and a login without 'view shared' see nothing")
    void privacy() {
        long a = create(A, "Grace that saves");
        saveWith(A, a, Map.of("INTRODUCTION", "<p>Amazing grace</p>", "NOTES", "<p>secretword for me only</p>"), Map.of());

        assertThat(status(() -> doc(B, a))).isEqualTo(404);
        assertThat(status(() -> doc(B_SHARED, a))).as("private even to a login that may read shared sermons").isEqualTo(404);
        assertThat(status(() -> doc(OTHER_CHURCH, a))).as("same login id in another church").isEqualTo(404);
        assertThat(ids(lib.list(B_SHARED, Map.of()))).isEmpty();
        assertThat(ids(lib.list(CHURCH, Map.of()))).as("church login sees shared sermons only").isEmpty();
        assertThat(hits(lib.search(B_SHARED, "grace", "keyword", "all"))).isEmpty();
        assertThat(hits(lib.search(OTHER_CHURCH, "grace", "keyword", "all"))).isEmpty();
        assertThat(ids(lib.list(A, Map.of()))).containsExactly(a);
        assertThat(status(() -> lib.compare(B_SHARED, a, a))).isEqualTo(404);
    }

    @Test @DisplayName("a sermon shared with church staff is read-only for others, without its private notes, and only for logins allowed to read shared sermons")
    void sharedSermon() {
        long a = create(A, "Shared sermon");
        saveWith(A, a, Map.of("INTRODUCTION", "<p>Open text about mercy</p>", "NOTES", "<p>secretword private</p>"), Map.of("visibility", "STAFF"));

        assertThat(status(() -> doc(B, a))).as("no 'view shared' permission").isEqualTo(404);
        Map<String, Object> seen = doc(B_SHARED, a);
        assertThat(seen.get("readOnly")).isEqualTo(true);
        assertThat(kinds(seen)).doesNotContain("NOTES").contains("INTRODUCTION");
        assertThat(seen.toString()).doesNotContain("secretword");
        assertThat(kinds(doc(CHURCH, a))).doesNotContain("NOTES");

        assertThat(status(() -> saveWith(B_SHARED, a, Map.of(), Map.of()))).isEqualTo(403);
        assertThat(status(() -> svc.delete(B_SHARED, a))).isEqualTo(403);
        assertThat(status(() -> svc.archive(B_SHARED, a))).isEqualTo(403);
        assertThat(status(() -> svc.favorite(B_SHARED, a, true))).isEqualTo(403);
        assertThat(status(() -> svc.versions(B_SHARED, a))).isEqualTo(403);

        assertThat(hits(lib.search(B_SHARED, "secretword", "keyword", "all"))).as("another login's notes never match").isEmpty();
        assertThat(hits(lib.search(A, "secretword", "keyword", "all"))).as("the author's own notes do").containsExactly(a);
        assertThat(hits(lib.search(B_SHARED, "mercy", "keyword", "all"))).containsExactly(a);
        assertThat(ids(lib.list(B_SHARED, Map.of("scope", "shared")))).containsExactly(a);
        assertThat(ids(lib.list(B_SHARED, Map.of("scope", "mine")))).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> cmp = (Map<String, Object>) lib.compare(B_SHARED, a, a).get("a");
        assertThat(cmp.toString()).doesNotContain("secretword");

        long copy = ((Number) svc.duplicate(B_SHARED, a).get("id")).longValue();
        Map<String, Object> c = doc(B_SHARED, copy);
        assertThat(c.get("readOnly")).isEqualTo(false);
        assertThat(kinds(c)).doesNotContain("NOTES");
        assertThat(c.toString()).doesNotContain("secretword");
        assertThat(status(() -> doc(A, copy))).as("the copy is private to its new owner").isEqualTo(404);
    }

    @Test @DisplayName("a save from an older copy is refused (409 STALE) unless the pastor chooses to save anyway")
    void staleSave() {
        long a = create(A, "Two devices");
        Map<String, Object> first = doc(A, a);
        Map<String, Object> second = doc(A, a);
        svc.save(A, a, body(first, Map.of("INTRODUCTION", "<p>from laptop</p>")), false);
        assertThatThrownBy(() -> svc.save(A, a, body(second, Map.of("INTRODUCTION", "<p>from phone</p>")), true))
                .isInstanceOf(PastorException.class).satisfies(e -> {
                    assertThat(((PastorException) e).status()).isEqualTo(409);
                    assertThat(((PastorException) e).code()).isEqualTo("STALE");
                });
        assertThat(doc(A, a).toString()).contains("from laptop").doesNotContain("from phone");
        Map<String, Object> forced = body(second, Map.of("INTRODUCTION", "<p>from phone</p>"));
        forced.put("force", true);
        svc.save(A, a, forced, false);
        assertThat(doc(A, a).toString()).contains("from phone");
        assertThat(status(() -> svc.save(A, a, Map.of("title", "x"), false))).as("no rowVersion").isEqualTo(400);
    }

    @Test @DisplayName("sections keep their order, sub-points hang under the point above, references and tags are saved, HTML is sanitised")
    @SuppressWarnings("unchecked")
    void sectionsRefsTags() {
        long a = create(A, "Order");
        Map<String, Object> d = doc(A, a);
        Map<String, Object> b = new LinkedHashMap<>((Map<String, Object>) d.get("sermon"));
        List<Map<String, Object>> secs = new ArrayList<>();
        secs.add(Map.of("kind", "POINT", "title", "One", "html", "<h2>Head</h2><p>x<span style=\"background-color: rgb(255, 255, 0);\">hi</span></p>"));
        secs.add(Map.of("kind", "SUBPOINT", "title", "One a", "html", "<p onclick=\"alert(1)\">sub</p><script>alert(2)</script><a href=\"javascript:alert(3)\">link</a>"));
        secs.add(Map.of("kind", "CONCLUSION", "title", "End", "html", "<p class=\"ql-align-center\">end</p>"));
        b.put("sections", secs);
        b.put("refs", List.of(Map.of("bookNo", 43, "chapter", 3, "verseFrom", 16, "verseTo", 18, "translation", "WEB", "role", "MAIN")));
        b.put("tags", List.of("Grace", "grace", "Easter"));
        b.put("mainRef", "jn 3:16");
        svc.save(A, a, b, false);

        Map<String, Object> after = doc(A, a);
        assertThat(kinds(after)).containsExactly("POINT", "SUBPOINT", "CONCLUSION");
        String html = after.get("sections").toString();
        assertThat(html).contains("<h2>Head</h2>").contains("background-color:rgb(255, 255, 0)").contains("class=\"ql-align-center\"")
                .doesNotContain("onclick").doesNotContain("<script").doesNotContain("javascript:").doesNotContain("href");
        assertThat(after.get("tags")).isEqualTo(List.of("Easter", "Grace"));
        assertThat(after.get("refs").toString()).contains("John 3:16-18").contains("WEB");
        assertThat(((Map<String, Object>) after.get("sermon")).get("mainRef")).isEqualTo("John 3:16");

        b.put("rowVersion", ((Map<String, Object>) after.get("sermon")).get("rowVersion"));
        b.put("refs", List.of(Map.of("bookNo", 43, "chapter", 30)));
        assertThat(status(() -> svc.save(A, a, b, false))).as("John has 21 chapters").isEqualTo(400);
        b.put("refs", List.of(Map.of("bookNo", 1, "chapter", 1, "translation", "NIV")));
        assertThat(status(() -> svc.save(A, a, b, false))).as("public-domain translations only").isEqualTo(400);
        b.put("refs", List.of());
        b.put("sections", List.of(Map.of("kind", "SONG", "html", "")));
        assertThat(status(() -> svc.save(A, a, b, false))).isEqualTo(400);
    }

    @Test @DisplayName("versions: every manual save is kept, a restore brings the old text back and keeps the current one as a version")
    @SuppressWarnings("unchecked")
    void versions() {
        long a = create(A, "Versions");
        saveWith(A, a, Map.of("INTRODUCTION", "<p>first wording</p>"), Map.of());
        saveWith(A, a, Map.of("INTRODUCTION", "<p>second wording</p>"), Map.of("title", "Versions renamed"));
        List<Map<String, Object>> vs = svc.versions(A, a);
        assertThat(vs).hasSize(3);
        Map<String, Object> v2 = vs.stream().filter(v -> ((Integer) v.get("versionNo")) == 2).findFirst().orElseThrow();
        Map<String, Object> preview = svc.version(A, a, (Long) v2.get("id"));
        assertThat(preview.get("snapshot").toString()).contains("first wording");

        Map<String, Object> restored = svc.restoreVersion(A, a, (Long) v2.get("id"));
        assertThat(restored.toString()).contains("first wording").doesNotContain("second wording");
        assertThat(((Map<String, Object>) restored.get("sermon")).get("title")).isEqualTo("Versions");
        assertThat(svc.versions(A, a)).hasSize(4).anyMatch(v -> "RESTORE".equals(v.get("reason")));
        Map<String, Object> keep = svc.version(A, a, (Long) svc.versions(A, a).get(0).get("id"));
        assertThat(keep.get("snapshot").toString()).as("the text before the restore is kept").contains("second wording");
        assertThat(status(() -> svc.version(A, a, 999_999L))).isEqualTo(404);

        Map<String, Object> d = doc(A, a);
        Map<String, Object> auto1 = body(d, Map.of("INTRODUCTION", "<p>auto</p>"));
        assertThat(svc.save(A, a, auto1, true).get("versionNo")).as("autosave right after a save adds no version").isNull();
    }

    @Test @DisplayName("archive keeps the status to restore; delete moves to Recently deleted and Undo brings it back; favourites and recent")
    void archiveDeleteFavoriteRecent() {
        long a = create(A, "Lifecycle");
        saveWith(A, a, Map.of(), Map.of("status", "READY"));
        svc.archive(A, a);
        assertThat(ids(lib.list(A, Map.of()))).doesNotContain(a);
        assertThat(ids(lib.list(A, Map.of("view", "archived")))).containsExactly(a);
        assertThat(status(() -> saveWith(A, a, Map.of(), Map.of("status", "DRAFT")))).isEqualTo(400);
        assertThat(svc.unarchive(A, a).get("status")).isEqualTo("READY");

        svc.favorite(A, a, true);
        assertThat(ids(lib.list(A, Map.of("favorite", "true")))).containsExactly(a);

        svc.delete(A, a);
        assertThat(ids(lib.list(A, Map.of("view", "all")))).isEmpty();
        assertThat(ids(lib.list(A, Map.of("view", "deleted")))).containsExactly(a);
        assertThat(status(() -> doc(A, a))).isEqualTo(404);
        assertThat(status(() -> svc.undelete(B, a))).isEqualTo(404);
        svc.undelete(A, a);
        assertThat(ids(lib.list(A, Map.of()))).containsExactly(a);

        doc(A, a);
        assertThat(svc.recent(A)).extracting(r -> r.get("id")).containsExactly(a);
        assertThat(svc.recent(B)).isEmpty();
    }

    @Test @DisplayName("series belong to their owner; deleting one keeps its sermons")
    @SuppressWarnings("unchecked")
    void series() {
        Map<String, Object> s = svc.saveSeries(A, null, Map.of("name", "Romans"));
        Long sid = (Long) s.get("id");
        assertThat(status(() -> svc.saveSeries(A, null, Map.of("name", "romans")))).isEqualTo(409);
        assertThat(svc.seriesList(B)).isEmpty();
        long a = create(A, "In series");
        saveWith(A, a, Map.of(), Map.of("seriesId", sid));
        assertThat(ids(lib.list(A, Map.of("seriesId", String.valueOf(sid))))).containsExactly(a);
        long b = create(B, "Ben's");
        assertThat(status(() -> saveWith(B, b, Map.of(), Map.of("seriesId", sid)))).as("another login's series").isEqualTo(400);
        svc.deleteSeries(A, sid);
        assertThat(((Map<String, Object>) doc(A, a).get("sermon")).get("seriesId")).isNull();
        assertThat(ids(lib.list(A, Map.of()))).containsExactly(a);
    }

    @Test @DisplayName("search: keyword stems, concept list (related words and passages) and Bible-reference overlap")
    void search() {
        long words = create(A, "Seventy times seven");
        saveWith(A, words, Map.of("INTRODUCTION", "<p>Forgiving a brother is hard.</p>"), Map.of());
        long merciful = create(A, "The kindness of God");
        saveWith(A, merciful, Map.of("INTRODUCTION", "<p>His mercy is new every morning.</p>"), Map.of());
        long prodigal = create(A, "Coming home");
        saveWith(A, prodigal, Map.of(), Map.of("refs", List.of(Map.of("bookNo", 42, "chapter", 15, "verseFrom", 20, "verseTo", 24, "role", "MAIN"))));
        long other = create(A, "Unrelated");
        saveWith(A, other, Map.of("INTRODUCTION", "<p>Church budget planning.</p>"), Map.of());

        assertThat(hits(lib.search(A, "forgiveness", "keyword", "all"))).containsExactly(words);
        List<Long> concept = hits(lib.search(A, "forgiveness", "concept", "all"));
        assertThat(concept).contains(words, merciful, prodigal).doesNotContain(other);
        assertThat(hits(lib.search(A, "Luke 15:11-32", "reference", "all"))).containsExactly(prodigal);
        assertThat(hits(lib.search(A, "Luke 15:1-10", "reference", "all"))).isEmpty();
        assertThat(hits(lib.search(A, "Luke 15", "reference", "all"))).containsExactly(prodigal);
        assertThat(status(() -> lib.search(A, "Hezekiah 4:2", "reference", "all"))).isEqualTo(400);
        assertThat(status(() -> lib.search(A, "the and of", "keyword", "all"))).isEqualTo(400);
        assertThat(lib.search(A, "100% _odd!", "keyword", "all").get("results")).isNotNull();   // LIKE wildcards escaped
    }

    @Test @DisplayName("Bible references: books, abbreviations, Roman numerals and chapter limits; every concept passage is valid")
    void bibleBooksAndConcepts() {
        assertThat(BibleBooks.count()).isEqualTo(66);
        assertThat(BibleBooks.parse("John 3:16").label()).isEqualTo("John 3:16");
        assertThat(BibleBooks.parse("1 Cor 13:4–7").label()).isEqualTo("1 Corinthians 13:4-7");
        assertThat(BibleBooks.parse("II Kings 5").label()).isEqualTo("2 Kings 5");
        assertThat(BibleBooks.parse("Isaiah 53:5").label()).isEqualTo("Isaiah 53:5");
        assertThat(BibleBooks.parse("Ps 23").label()).isEqualTo("Psalms 23");
        assertThat(BibleBooks.parse("Song of Solomon 2:4").label()).isEqualTo("Song of Solomon 2:4");
        assertThat(BibleBooks.parse("Rom. 8:28, 29").label()).isEqualTo("Romans 8:28");
        assertThat(BibleBooks.parse("Jude 3").label()).isEqualTo("Jude 1:3");
        assertThat(BibleBooks.parse("John 22:1")).isNull();
        assertThat(BibleBooks.parse("John 3:18-16")).isNull();
        assertThat(BibleBooks.parse("Hezekiah 1")).isNull();
        assertThat(BibleBooks.parse("<script>")).isNull();
        assertThat(BibleBooks.parse("Luke 15:11-32").overlaps(BibleBooks.parse("Luke 15:20"))).isTrue();
        assertThat(BibleBooks.parse("Luke 15:1-10").overlaps(BibleBooks.parse("Luke 15:20"))).isFalse();

        ConceptCatalog cc = new ConceptCatalog();
        assertThat(cc.themes()).hasSizeGreaterThanOrEqualTo(100);
        for (ConceptCatalog.Theme t : cc.themes()) {
            assertThat(t.terms()).as(t.name()).isNotEmpty();
            for (String p : t.passages()) assertThat(BibleBooks.parse(p)).as(t.name() + " → " + p).isNotNull();
        }
        ConceptCatalog.Expansion e = cc.expand("forgiveness");
        assertThat(e.themes()).contains("Forgiveness");
        assertThat(e.stems()).contains("mercy", "pardon");
        assertThat(e.passages()).extracting(BibleBooks.Ref::label).contains("Luke 15:11-32");
        assertThat(cc.expand("budget").isEmpty()).isTrue();

        assertThat(TextStem.stem("forgiveness")).isEqualTo(TextStem.stem("forgiving")).isEqualTo(TextStem.stem("forgive"));
        assertThat(SermonHtmlSanitizer.plainText("<p>a &amp; b</p><p>c</p>")).isEqualTo("a & b\nc");
    }

    /* ── controller gates ────────────────────────────────────────────────── */

    static MockHttpServletRequest staff(String privileges, Long loginId) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "pastor"); s.setAttribute("role", "User"); s.setAttribute("church", false);
        s.setAttribute("clientId", "CHR-1"); s.setAttribute("appClientId", "CHR-1");
        if (loginId != null) s.setAttribute("loginId", loginId);
        if (privileges != null) s.setAttribute("privileges", privileges);
        MockHttpServletRequest r = new MockHttpServletRequest(); r.setSession(s); return r;
    }

    @Test @DisplayName("API: My Sermons for any change; View Shared Sermons alone may only read; members, missing permission and old sessions refused")
    void controllerGates() {
        PastorSermonController c = new PastorSermonController(svc, lib);
        String full = "{\"pastor\":true,\"pastor.sermons\":true}";
        String sharedOnly = "{\"pastor\":true,\"pastor.sermons\":false,\"pastor.sermons.shared\":true}";

        ResponseEntity<Map<String, Object>> created = c.create(staff(full, 5L), Map.of("title", "Hello"));
        assertThat(created.getStatusCode().value()).isEqualTo(200);
        assertThat(c.list(staff(full, 5L), Map.of()).getBody().get("total")).isEqualTo(1);

        assertThat(c.list(staff(sharedOnly, 6L), Map.of()).getStatusCode().value()).isEqualTo(200);
        assertThat(c.create(staff(sharedOnly, 6L), Map.of("title", "x")).getStatusCode().value()).isEqualTo(403);
        assertThat(c.list(staff("{\"pastor\":true}", 6L), Map.of()).getStatusCode().value()).isEqualTo(403);
        assertThat(c.list(staff(null, 6L), Map.of()).getStatusCode().value()).isEqualTo(403);
        assertThat(c.list(staff(full, null), Map.of()).getStatusCode().value()).as("session without login id").isEqualTo(401);
        assertThat(c.list(new MockHttpServletRequest(), Map.of()).getStatusCode().value()).isEqualTo(401);

        MockHttpSession m = new MockHttpSession();
        m.setAttribute("username", "m"); m.setAttribute("role", "Member"); m.setAttribute("memberId", 3); m.setAttribute("clientId", "CHR-1");
        m.setAttribute("loginId", 5L); m.setAttribute("memberPrivileges", full);
        MockHttpServletRequest member = new MockHttpServletRequest(); member.setSession(m);
        assertThat(c.list(member, Map.of()).getStatusCode().value()).isEqualTo(403);

        Long id = ((Number) created.getBody().get("id")).longValue();
        ResponseEntity<Map<String, Object>> other = c.get(staff(full, 6L), id);
        assertThat(other.getStatusCode().value()).isEqualTo(404);
        assertThat(other.getBody().get("code")).isEqualTo("NOT_FOUND");
        assertThat(c.editorPage(staff(null, 5L))).doesNotStartWith("forward:/pastorSermon");
        assertThat(c.editorPage(staff(full, 5L))).isEqualTo("forward:/pastorSermon.html");
        assertThat(c.libraryPage(staff(sharedOnly, 5L))).isEqualTo("forward:/pastorLibrary.html");
    }

    @Test @DisplayName("the library and search SQL always carries the church and the owner / shared rule")
    void sqlCarriesTenantAndOwner() throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/churchgeniuspro/pastor/service/SermonLibraryService.java"));
        assertThat(src).doesNotContain("INSERT ").doesNotContain("UPDATE ").doesNotContain("DELETE ");
        for (String from : List.of("FROM pc_sermon s", "FROM pc_sermon_section sec", "FROM pc_sermon_ref r", "FROM pc_sermon_tag st")) {
            int at = src.indexOf(from);
            assertThat(at).as(from).isPositive();
        }
        assertThat(src.split("app_client_id = :cid", -1).length - 1).isGreaterThanOrEqualTo(9);
        assertThat(src).contains("(sec.kind <> 'NOTES' OR s.owner_login_id = :me)");
        String service = Files.readString(Path.of("src/main/java/com/churchgeniuspro/pastor/service/SermonService.java"));
        assertThat(service).doesNotContain(".findById(").doesNotContain("findAll(");
    }
}
