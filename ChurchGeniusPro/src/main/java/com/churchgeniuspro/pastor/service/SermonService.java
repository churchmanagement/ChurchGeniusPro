package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.entity.PcRecent;
import com.churchgeniuspro.pastor.entity.PcSeries;
import com.churchgeniuspro.pastor.entity.PcSermon;
import com.churchgeniuspro.pastor.entity.PcSermonRef;
import com.churchgeniuspro.pastor.entity.PcSermonSection;
import com.churchgeniuspro.pastor.entity.PcSermonTag;
import com.churchgeniuspro.pastor.entity.PcSermonVersion;
import com.churchgeniuspro.pastor.entity.PcTag;
import com.churchgeniuspro.pastor.repository.PcRecentRepository;
import com.churchgeniuspro.pastor.repository.PcSeriesRepository;
import com.churchgeniuspro.pastor.repository.PcSermonRefRepository;
import com.churchgeniuspro.pastor.repository.PcSermonRepository;
import com.churchgeniuspro.pastor.repository.PcSermonSectionRepository;
import com.churchgeniuspro.pastor.repository.PcSermonTagRepository;
import com.churchgeniuspro.pastor.repository.PcSermonVersionRepository;
import com.churchgeniuspro.pastor.repository.PcTagRepository;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.pastor.util.SermonHtmlSanitizer;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Pastor's Corner sermons (Phase B): create, open, save and autosave, sections, Bible references,
 * tags, series, favourites, recently opened, duplicate, archive / restore, delete / undo delete and
 * version history.
 *
 * <p>Privacy rule (decision 4, 2026-12-02), applied to every read and write here:
 * <ul>
 *   <li>every lookup is by church AND id; nothing is read across churches;</li>
 *   <li>a sermon is readable by its owner, or — when its owner marked it "Shared with church staff"
 *       — by another login of the same church that may read shared sermons; then never its NOTES
 *       sections (private notes) and always read-only;</li>
 *   <li>every change is owner-only.</li>
 * </ul>
 * No AI, no e-mail, nothing outside the {@code pc_*} tables is written.
 */
@Service
public class SermonService {

    private static final Logger log = LoggerFactory.getLogger(SermonService.class);

    public static final String NOTES = "NOTES";
    public static final Set<String> EDITABLE_STATUSES = Set.of(PcSermon.STATUS_DRAFT, PcSermon.STATUS_READY, PcSermon.STATUS_PREACHED);
    public static final List<String> TRANSLATIONS = List.of("KJV", "WEB", "ASV");

    static final int MAX_SECTIONS = 200;
    static final int MAX_REFS = 100;
    static final int MAX_TAGS = 20;
    static final int RECENT_KEEP = 20;
    static final int AUTOSAVE_KEEP = 20;
    static final int AUTOSAVE_VERSION_MINUTES = 10;

    private final PcSermonRepository sermons;
    private final PcSermonSectionRepository sections;
    private final PcSermonRefRepository refs;
    private final PcSermonVersionRepository versions;
    private final PcSeriesRepository series;
    private final PcTagRepository tags;
    private final PcSermonTagRepository sermonTags;
    private final PcRecentRepository recents;
    private final TransactionTemplate tx;
    private final ObjectMapper json = new ObjectMapper();

    public SermonService(PcSermonRepository sermons, PcSermonSectionRepository sections, PcSermonRefRepository refs,
                         PcSermonVersionRepository versions, PcSeriesRepository series, PcTagRepository tags,
                         PcSermonTagRepository sermonTags, PcRecentRepository recents,
                         PlatformTransactionManager transactionManager) {
        this.sermons = sermons;
        this.sections = sections;
        this.refs = refs;
        this.versions = versions;
        this.series = series;
        this.tags = tags;
        this.sermonTags = sermonTags;
        this.recents = recents;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /* ═══ access ═════════════════════════════════════════════════════════════ */

    /** True when the viewer may read the sermon (owner, or shared with staff and the viewer may read shared). */
    public static boolean readable(PastorViewer v, PcSermon s) {
        if (v == null || s == null || s.getDeletedAt() != null) return false;
        if (!Objects.equals(v.clientId(), s.getAppClientId())) return false;
        if (Objects.equals(v.loginId(), s.getOwnerLoginId())) return true;
        return v.canShared() && PcSermon.VIS_STAFF.equals(s.getVisibility());
    }

    public static boolean owns(PastorViewer v, PcSermon s) {
        return v != null && s != null && Objects.equals(v.clientId(), s.getAppClientId())
                && Objects.equals(v.loginId(), s.getOwnerLoginId());
    }

    private PcSermon readableOr404(PastorViewer v, Long id) {
        PcSermon s = id == null ? null : sermons.findByIdAndAppClientId(id, v.clientId()).orElse(null);
        if (!readable(v, s)) throw PastorException.notFound();
        return s;
    }

    /** Owner-only; deleted sermons too when {@code includeDeleted}. Another login's sermon reads as "not found". */
    private PcSermon ownedOr404(PastorViewer v, Long id, boolean includeDeleted) {
        PcSermon s = id == null ? null : sermons.findByIdAndAppClientId(id, v.clientId()).orElse(null);
        if (s == null || (!includeDeleted && s.getDeletedAt() != null)) throw PastorException.notFound();
        if (!owns(v, s)) {
            if (readable(v, s)) throw PastorException.ownerOnly();
            throw PastorException.notFound();
        }
        return s;
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(st -> work.get());
    }

    /* ═══ meta ═══════════════════════════════════════════════════════════════ */

    public Map<String, Object> meta(PastorViewer v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kinds", PcSermonSection.KINDS);
        m.put("statuses", List.of(PcSermon.STATUS_DRAFT, PcSermon.STATUS_READY, PcSermon.STATUS_PREACHED, PcSermon.STATUS_ARCHIVED));
        m.put("translations", TRANSLATIONS);
        m.put("books", BibleBooks.all());
        m.put("series", seriesList(v));
        m.put("tags", tags.findByAppClientIdAndOwnerLoginIdOrderByNameAsc(v.clientId(), v.loginId())
                .stream().map(t -> Map.of("id", (Object) t.getId(), "name", t.getName())).toList());
        return m;
    }

    /* ═══ create / open ══════════════════════════════════════════════════════ */

    /** Creates a sermon owned by the viewer. {@code template} "outline" adds the usual sections. */
    public Map<String, Object> create(PastorViewer v, Map<String, Object> body) {
        String title = limit(str(body.get("title")), 300, "Title");
        if (title.isBlank()) title = "Untitled sermon";
        String subject = limit(str(body.get("subject")), 300, "Subject");
        String mainRefText = str(body.get("mainRef"));
        BibleBooks.Ref mainRef = null;
        if (!mainRefText.isBlank()) {
            mainRef = BibleBooks.parse(mainRefText);
            if (mainRef == null) throw PastorException.bad("“" + mainRefText + "” is not a Bible reference I recognise. Try a form like “John 3:16-18” or leave it blank.");
        }
        String template = str(body.get("template")).toLowerCase(Locale.ROOT);
        final String fTitle = title;
        final BibleBooks.Ref fRef = mainRef;
        return inTx(() -> {
            PcSermon s = new PcSermon();
            s.setAppClientId(v.clientId());
            s.setOwnerLoginId(v.loginId());
            s.setOwnerName(v.name());
            s.setPreacherName(v.name());
            s.setTitle(fTitle);
            s.setSubject(subject.isBlank() ? null : subject);
            s.setMainRef(fRef == null ? null : fRef.label());
            s = sermons.saveAndFlush(s);
            List<String[]> starter = "blank".equals(template)
                    ? List.<String[]>of(new String[]{"INTRODUCTION", "Introduction"})
                    : List.of(new String[]{"INTRODUCTION", "Introduction"}, new String[]{"POINT", "Point 1"},
                              new String[]{"POINT", "Point 2"}, new String[]{"POINT", "Point 3"},
                              new String[]{"APPLICATION", "Application"}, new String[]{"CONCLUSION", "Conclusion"},
                              new String[]{"PRAYER", "Closing prayer"}, new String[]{NOTES, "My private notes"});
            int order = 0;
            for (String[] k : starter) {
                PcSermonSection sec = new PcSermonSection();
                sec.setAppClientId(v.clientId());
                sec.setSermonId(s.getId());
                sec.setKind(k[0]);
                sec.setTitle(k[1]);
                sec.setSortOrder(order++);
                sec.setBodyHtml("");
                sec.setBodyText("");
                sections.save(sec);
            }
            if (fRef != null) refs.save(refRow(v.clientId(), s.getId(), fRef, "KJV", PcSermonRef.ROLE_MAIN));
            addVersion(s, "MANUAL", v.name());
            log.info("Pastor's Corner: sermon {} created (church={}, login={})", s.getId(), v.clientId(), v.loginId());
            return Map.<String, Object>of("id", s.getId());
        });
    }

    /** The whole sermon for the editor; records it as recently opened for the viewer. */
    public Map<String, Object> get(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon s = readableOr404(v, id);
            touchRecent(v, s.getId());
            return document(v, s);
        });
    }

    private Map<String, Object> document(PastorViewer v, PcSermon s) {
        boolean mine = owns(v, s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sermon", sermonMap(s, v));
        out.put("mine", mine);
        out.put("readOnly", !mine);
        List<Map<String, Object>> secs = new ArrayList<>();
        for (PcSermonSection sec : sections.findByAppClientIdAndSermonIdOrderBySortOrderAscIdAsc(v.clientId(), s.getId())) {
            if (!mine && NOTES.equals(sec.getKind())) continue;            // private notes stay private
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", sec.getId());
            m.put("kind", sec.getKind());
            m.put("title", sec.getTitle());
            m.put("html", sec.getBodyHtml() == null ? "" : sec.getBodyHtml());
            secs.add(m);
        }
        out.put("sections", secs);
        out.put("refs", refs.findByAppClientIdAndSermonIdOrderByIdAsc(v.clientId(), s.getId()).stream().map(SermonService::refMap).toList());
        out.put("tags", tagNames(v.clientId(), s.getId()));
        return out;
    }

    Map<String, Object> sermonMap(PcSermon s, PastorViewer v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("title", s.getTitle());
        m.put("subject", s.getSubject());
        m.put("mainRef", s.getMainRef());
        m.put("status", s.getStatus());
        m.put("visibility", s.getVisibility());
        m.put("preachDate", iso(s.getPreachDate()));
        m.put("preacherName", s.getPreacherName());
        m.put("seriesId", s.getSeriesId());
        m.put("seriesName", s.getSeriesId() == null ? null
                : series.findByIdAndAppClientId(s.getSeriesId(), s.getAppClientId()).map(PcSeries::getName).orElse(null));
        m.put("estMinutes", s.getEstMinutes());
        m.put("prepDeadline", iso(s.getPrepDeadline()));
        m.put("favorite", owns(v, s) && s.isFavorite());
        m.put("ownerName", s.getOwnerName());
        m.put("rowVersion", s.getRowVersion());
        m.put("eventId", s.getEventId());
        m.put("meetingId", s.getMeetingId());
        m.put("occurrenceDate", iso(s.getOccurrenceDate()));
        m.put("createdAt", s.getCreatedAt() == null ? null : s.getCreatedAt().toString());
        m.put("updatedAt", s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
        m.put("archivedAt", s.getArchivedAt() == null ? null : s.getArchivedAt().toString());
        return m;
    }

    static Map<String, Object> refMap(PcSermonRef r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("bookNo", r.getBookNo());
        m.put("book", BibleBooks.name(r.getBookNo()));
        m.put("chapter", r.getChapter());
        m.put("verseFrom", r.getVerseFrom());
        m.put("verseTo", r.getVerseTo());
        m.put("translation", r.getTranslation());
        m.put("role", r.getRefRole());
        BibleBooks.Ref p = BibleBooks.of(r.getBookNo(), r.getChapter(), r.getVerseFrom(), r.getVerseTo());
        m.put("label", p == null ? "" : p.label());
        return m;
    }

    /* ═══ save / autosave ════════════════════════════════════════════════════ */

    /**
     * Saves the whole sermon document. {@code body.rowVersion} must be the version the page loaded;
     * when another device saved in between the save is refused with 409 STALE — unless
     * {@code force=true} (the pastor chose "Save my copy anyway"). Never silent.
     */
    public Map<String, Object> save(PastorViewer v, Long id, Map<String, Object> body, boolean autosave) {
        Long expected = longOrNull(body.get("rowVersion"));
        if (expected == null) throw PastorException.bad("The sermon could not be saved: reload the page and try again.");
        boolean force = Boolean.TRUE.equals(body.get("force"));
        Parsed p = parse(v, body);
        try {
            return inTx(() -> {
                PcSermon s = ownedOr404(v, id, false);
                if (!force && !Objects.equals(expected, s.getRowVersion())) {
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("serverRowVersion", s.getRowVersion());
                    extra.put("serverUpdatedAt", s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
                    throw new PastorException(409, "STALE",
                            "This sermon was saved from another window or device after you opened it. Reload to see that copy, or save yours anyway.", extra);
                }
                if (PcSermon.STATUS_ARCHIVED.equals(s.getStatus()) && p.status != null)
                    throw PastorException.bad("This sermon is archived. Restore it before editing.");
                apply(v, s, p);
                PcSermon saved = sermons.saveAndFlush(s);
                List<Long> ids = writeSections(v, saved, p.sections);
                writeRefs(v, saved.getId(), p.refs);
                writeTags(v, saved.getId(), p.tags);
                Integer versionNo = null;
                if (!autosave || autosaveVersionDue(v.clientId(), saved.getId())) {
                    versionNo = addVersion(saved, autosave ? "AUTOSAVE" : "MANUAL", v.name()).getVersionNo();
                }
                if (autosave) pruneAutosaves(v.clientId(), saved.getId());
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("rowVersion", saved.getRowVersion());
                out.put("updatedAt", saved.getUpdatedAt().toString());
                out.put("sectionIds", ids);
                out.put("versionNo", versionNo);
                return out;
            });
        } catch (OptimisticLockingFailureException e) {
            throw new PastorException(409, "STALE",
                    "This sermon was saved from another window or device at the same moment. Reload to see that copy, or save yours anyway.");
        }
    }

    /** What a save carries, validated before any write. */
    record Parsed(String title, String subject, String mainRef, String status, String visibility, LocalDate preachDate,
                  String preacherName, Long seriesId, boolean seriesGiven, Integer estMinutes, LocalDate prepDeadline,
                  List<SectionIn> sections, List<RefIn> refs, List<String> tags) {}

    record SectionIn(Long id, String kind, String title, String html, String text) {}

    record RefIn(BibleBooks.Ref ref, String translation, String role) {}

    @SuppressWarnings("unchecked")
    Parsed parse(PastorViewer v, Map<String, Object> body) {
        String title = limit(str(body.get("title")), 300, "Title");
        if (title.isBlank()) throw PastorException.bad("Please give the sermon a title.");
        String status = str(body.get("status")).toUpperCase(Locale.ROOT);
        if (status.isEmpty()) status = null;
        else if (!EDITABLE_STATUSES.contains(status)) throw PastorException.bad("Status must be Draft, Ready or Preached.");
        String vis = str(body.get("visibility")).toUpperCase(Locale.ROOT);
        if (vis.isEmpty()) vis = null;
        else if (!PcSermon.VIS_PRIVATE.equals(vis) && !PcSermon.VIS_STAFF.equals(vis)) throw PastorException.bad("Visibility must be Private or Shared with church staff.");
        Integer est = intOrNull(body.get("estMinutes"), "Estimated minutes");
        if (est != null && (est < 1 || est > 600)) throw PastorException.bad("Estimated minutes must be between 1 and 600.");
        String mainRef = str(body.get("mainRef"));
        if (!mainRef.isBlank()) {
            BibleBooks.Ref r = BibleBooks.parse(mainRef);
            if (r == null) throw PastorException.bad("“" + mainRef + "” is not a Bible reference I recognise. Try a form like “John 3:16-18”.");
            mainRef = r.label();
        }

        List<SectionIn> secs = new ArrayList<>();
        Object rawSecs = body.get("sections");
        if (rawSecs instanceof List<?> list) {
            if (list.size() > MAX_SECTIONS) throw PastorException.bad("A sermon can have at most " + MAX_SECTIONS + " sections.");
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Map<String, Object> mm = (Map<String, Object>) m;
                String kind = str(mm.get("kind")).toUpperCase(Locale.ROOT);
                if (!PcSermonSection.KINDS.contains(kind)) throw PastorException.bad("Unknown section type: " + kind + ".");
                String html = str(mm.get("html"));
                if (html.length() > SermonHtmlSanitizer.MAX_LENGTH * 2) throw PastorException.bad("One section is too long to save. Split it into two sections.");
                String clean = SermonHtmlSanitizer.sanitize(html);
                if (clean.length() > SermonHtmlSanitizer.MAX_LENGTH) throw PastorException.bad("One section is too long to save. Split it into two sections.");
                secs.add(new SectionIn(longOrNull(mm.get("id")), kind, limit(str(mm.get("title")), 300, "Section title"),
                        clean, SermonHtmlSanitizer.plainText(clean)));
            }
        }

        List<RefIn> refList = new ArrayList<>();
        Object rawRefs = body.get("refs");
        if (rawRefs instanceof List<?> list) {
            if (list.size() > MAX_REFS) throw PastorException.bad("A sermon can have at most " + MAX_REFS + " Bible references.");
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                Map<String, Object> mm = (Map<String, Object>) m;
                Integer book = intOrNull(mm.get("bookNo"), "Book");
                Integer ch = intOrNull(mm.get("chapter"), "Chapter");
                BibleBooks.Ref r = (book == null || ch == null) ? null
                        : BibleBooks.of(book, ch, intOrNull(mm.get("verseFrom"), "Verse"), intOrNull(mm.get("verseTo"), "Verse"));
                if (r == null) throw PastorException.bad("One Bible reference is not valid — check the book, chapter and verses.");
                String tr = str(mm.get("translation")).toUpperCase(Locale.ROOT);
                if (tr.isEmpty()) tr = "KJV";
                if (!TRANSLATIONS.contains(tr)) throw PastorException.bad("Only KJV, WEB and ASV (public domain) are available.");
                String role = PcSermonRef.ROLE_MAIN.equalsIgnoreCase(str(mm.get("role"))) ? PcSermonRef.ROLE_MAIN : PcSermonRef.ROLE_SUPPORTING;
                refList.add(new RefIn(r, tr, role));
            }
        }

        List<String> tagList = new ArrayList<>();
        Object rawTags = body.get("tags");
        if (rawTags instanceof List<?> list) {
            Set<String> seen = new HashSet<>();
            for (Object o : list) {
                String t = str(o).replaceAll("\\s+", " ").trim();
                if (t.isEmpty()) continue;
                if (t.length() > 80) throw PastorException.bad("Tags can be at most 80 characters.");
                if (seen.add(t.toLowerCase(Locale.ROOT))) tagList.add(t);
            }
            if (tagList.size() > MAX_TAGS) throw PastorException.bad("A sermon can have at most " + MAX_TAGS + " tags.");
        }

        boolean seriesGiven = body.containsKey("seriesId");
        Long seriesId = longOrNull(body.get("seriesId"));
        if (seriesId != null && series.findByIdAndAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(seriesId, v.clientId(), v.loginId()).isEmpty())
            throw PastorException.bad("That series was not found.");

        return new Parsed(title, limit(str(body.get("subject")), 300, "Subject"), mainRef, status, vis,
                dateOrNull(body.get("preachDate"), "Preaching date"), limit(str(body.get("preacherName")), 200, "Preacher"),
                seriesId, seriesGiven, est, dateOrNull(body.get("prepDeadline"), "Preparation deadline"),
                rawSecs instanceof List ? secs : null, rawRefs instanceof List ? refList : null, rawTags instanceof List ? tagList : null);
    }

    private void apply(PastorViewer v, PcSermon s, Parsed p) {
        s.setTitle(p.title);
        s.setSubject(blankToNull(p.subject));
        s.setMainRef(blankToNull(p.mainRef));
        if (p.status != null) s.setStatus(p.status);
        if (p.visibility != null) s.setVisibility(p.visibility);
        s.setPreachDate(p.preachDate);
        s.setPreacherName(blankToNull(p.preacherName));
        if (p.seriesGiven) s.setSeriesId(p.seriesId);
        s.setEstMinutes(p.estMinutes);
        s.setPrepDeadline(p.prepDeadline);
        s.setUpdatedAt(LocalDateTime.now());
        s.setEmbeddedAt(null);                       // meaning-search index is rebuilt (Phase E)
    }

    private List<Long> writeSections(PastorViewer v, PcSermon s, List<SectionIn> in) {
        List<PcSermonSection> existing = sections.findByAppClientIdAndSermonIdOrderBySortOrderAscIdAsc(v.clientId(), s.getId());
        if (in == null) return existing.stream().map(PcSermonSection::getId).toList();
        Map<Long, PcSermonSection> byId = new HashMap<>();
        for (PcSermonSection e : existing) byId.put(e.getId(), e);
        Set<Long> keep = new HashSet<>();
        List<Long> ids = new ArrayList<>();
        Long currentPoint = null;
        int order = 0;
        LocalDateTime now = LocalDateTime.now();
        for (SectionIn si : in) {
            PcSermonSection sec = si.id() == null ? null : byId.get(si.id());
            if (sec == null || keep.contains(sec.getId())) {          // unknown / foreign id = a new section
                sec = new PcSermonSection();
                sec.setAppClientId(v.clientId());
                sec.setSermonId(s.getId());
            }
            sec.setKind(si.kind());
            sec.setTitle(blankToNull(si.title()));
            sec.setBodyHtml(si.html());
            sec.setBodyText(si.text());
            sec.setSortOrder(order++);
            sec.setUpdatedAt(now);
            sec.setParentId("SUBPOINT".equals(si.kind()) ? currentPoint : null);
            sec = sections.save(sec);
            if ("POINT".equals(si.kind())) currentPoint = sec.getId();
            keep.add(sec.getId());
            ids.add(sec.getId());
        }
        for (PcSermonSection e : existing) if (!keep.contains(e.getId())) sections.delete(e);
        return ids;
    }

    private void writeRefs(PastorViewer v, Long sermonId, List<RefIn> in) {
        if (in == null) return;
        refs.deleteByAppClientIdAndSermonId(v.clientId(), sermonId);
        refs.flush();
        for (RefIn r : in) refs.save(refRow(v.clientId(), sermonId, r.ref(), r.translation(), r.role()));
    }

    private static PcSermonRef refRow(String cid, Long sermonId, BibleBooks.Ref r, String translation, String role) {
        PcSermonRef row = new PcSermonRef();
        row.setAppClientId(cid);
        row.setSermonId(sermonId);
        row.setBookNo(r.bookNo());
        row.setChapter(r.chapter());
        row.setVerseFrom(r.verseFrom());
        row.setVerseTo(r.verseTo());
        row.setTranslation(translation);
        row.setRefRole(role);
        return row;
    }

    private void writeTags(PastorViewer v, Long sermonId, List<String> names) {
        if (names == null) return;
        sermonTags.deleteByAppClientIdAndSermonId(v.clientId(), sermonId);
        sermonTags.flush();
        for (String n : names) {
            PcTag t = tags.findByAppClientIdAndOwnerLoginIdAndNameIgnoreCase(v.clientId(), v.loginId(), n).orElseGet(() -> {
                PcTag nt = new PcTag();
                nt.setAppClientId(v.clientId());
                nt.setOwnerLoginId(v.loginId());
                nt.setName(n);
                return tags.saveAndFlush(nt);
            });
            PcSermonTag link = new PcSermonTag();
            link.setAppClientId(v.clientId());
            link.setSermonId(sermonId);
            link.setTagId(t.getId());
            sermonTags.save(link);
        }
    }

    private List<String> tagNames(String cid, Long sermonId) {
        List<Long> ids = sermonTags.findByAppClientIdAndSermonId(cid, sermonId).stream().map(PcSermonTag::getTagId).toList();
        if (ids.isEmpty()) return List.of();
        return tags.findByAppClientIdAndIdIn(cid, ids).stream().map(PcTag::getName)
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /* ═══ simple actions ═════════════════════════════════════════════════════ */

    public Map<String, Object> favorite(PastorViewer v, Long id, boolean on) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, false);
            s.setFavorite(on);
            s = sermons.saveAndFlush(s);
            return Map.<String, Object>of("favorite", s.isFavorite(), "rowVersion", s.getRowVersion());
        });
    }

    public Map<String, Object> archive(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, false);
            if (!PcSermon.STATUS_ARCHIVED.equals(s.getStatus())) {
                s.setStatusBeforeArchive(s.getStatus());
                s.setStatus(PcSermon.STATUS_ARCHIVED);
                s.setArchivedAt(LocalDateTime.now());
                s.setUpdatedAt(LocalDateTime.now());
                s = sermons.saveAndFlush(s);
            }
            return Map.<String, Object>of("status", s.getStatus(), "rowVersion", s.getRowVersion());
        });
    }

    public Map<String, Object> unarchive(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, false);
            if (PcSermon.STATUS_ARCHIVED.equals(s.getStatus())) {
                String back = s.getStatusBeforeArchive();
                s.setStatus(back != null && EDITABLE_STATUSES.contains(back) ? back : PcSermon.STATUS_DRAFT);
                s.setStatusBeforeArchive(null);
                s.setArchivedAt(null);
                s.setUpdatedAt(LocalDateTime.now());
                s = sermons.saveAndFlush(s);
            }
            return Map.<String, Object>of("status", s.getStatus(), "rowVersion", s.getRowVersion());
        });
    }

    /** Moves the sermon to Recently deleted (soft delete — "Undo delete" brings it back whole). */
    public Map<String, Object> delete(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, false);
            s.setDeletedAt(LocalDateTime.now());
            sermons.saveAndFlush(s);
            log.info("Pastor's Corner: sermon {} moved to Recently deleted (church={}, login={})", id, v.clientId(), v.loginId());
            return Map.<String, Object>of("deleted", true);
        });
    }

    public Map<String, Object> undelete(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, true);
            s.setDeletedAt(null);
            s.setUpdatedAt(LocalDateTime.now());
            sermons.saveAndFlush(s);
            return Map.<String, Object>of("deleted", false);
        });
    }

    /**
     * Copies a sermon into a new private draft owned by the viewer. A sermon another login shared can
     * be copied too (as a starting point) — without its private notes, which the viewer never sees.
     */
    public Map<String, Object> duplicate(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSermon src = readableOr404(v, id);
            boolean mine = owns(v, src);
            PcSermon c = new PcSermon();
            c.setAppClientId(v.clientId());
            c.setOwnerLoginId(v.loginId());
            c.setOwnerName(v.name());
            c.setTitle(limitSilently("Copy of " + src.getTitle(), 300));
            c.setSubject(src.getSubject());
            c.setMainRef(src.getMainRef());
            c.setPreacherName(v.name());
            c.setEstMinutes(src.getEstMinutes());
            c.setSeriesId(mine ? src.getSeriesId() : null);
            c = sermons.saveAndFlush(c);
            int order = 0;
            Long currentPoint = null;
            for (PcSermonSection s : sections.findByAppClientIdAndSermonIdOrderBySortOrderAscIdAsc(v.clientId(), src.getId())) {
                if (!mine && NOTES.equals(s.getKind())) continue;
                PcSermonSection n = new PcSermonSection();
                n.setAppClientId(v.clientId());
                n.setSermonId(c.getId());
                n.setKind(s.getKind());
                n.setTitle(s.getTitle());
                n.setBodyHtml(s.getBodyHtml());
                n.setBodyText(s.getBodyText());
                n.setSortOrder(order++);
                n.setParentId("SUBPOINT".equals(s.getKind()) ? currentPoint : null);
                n = sections.save(n);
                if ("POINT".equals(s.getKind())) currentPoint = n.getId();
            }
            for (PcSermonRef r : refs.findByAppClientIdAndSermonIdOrderByIdAsc(v.clientId(), src.getId())) {
                BibleBooks.Ref p = BibleBooks.of(r.getBookNo(), r.getChapter(), r.getVerseFrom(), r.getVerseTo());
                if (p != null) refs.save(refRow(v.clientId(), c.getId(), p, r.getTranslation(), r.getRefRole()));
            }
            if (mine) writeTags(v, c.getId(), tagNames(v.clientId(), src.getId()));
            addVersion(c, "MANUAL", v.name());
            return Map.<String, Object>of("id", c.getId());
        });
    }

    /* ═══ recently opened ════════════════════════════════════════════════════ */

    private void touchRecent(PastorViewer v, Long sermonId) {
        PcRecent r = recents.findByAppClientIdAndOwnerLoginIdAndSermonId(v.clientId(), v.loginId(), sermonId).orElseGet(() -> {
            PcRecent n = new PcRecent();
            n.setAppClientId(v.clientId());
            n.setOwnerLoginId(v.loginId());
            n.setSermonId(sermonId);
            return n;
        });
        r.setViewedAt(LocalDateTime.now());
        recents.save(r);
        List<PcRecent> all = recents.findByAppClientIdAndOwnerLoginIdOrderByViewedAtDesc(v.clientId(), v.loginId());
        for (int i = RECENT_KEEP; i < all.size(); i++) recents.delete(all.get(i));
    }

    /** The viewer's recently opened sermons that are still readable, newest first. */
    public List<Map<String, Object>> recent(PastorViewer v) {
        return inTx(() -> {
            List<Map<String, Object>> out = new ArrayList<>();
            for (PcRecent r : recents.findByAppClientIdAndOwnerLoginIdOrderByViewedAtDesc(v.clientId(), v.loginId())) {
                PcSermon s = sermons.findByIdAndAppClientId(r.getSermonId(), v.clientId()).orElse(null);
                if (!readable(v, s)) continue;
                Map<String, Object> m = new LinkedHashMap<>(PastorDashboardService.row(s));
                m.put("viewedAt", r.getViewedAt().toString());
                m.put("mine", owns(v, s));
                if (!owns(v, s)) m.put("ownerName", s.getOwnerName());
                out.add(m);
            }
            return out;
        });
    }

    /* ═══ versions ═══════════════════════════════════════════════════════════ */

    private PcSermonVersion addVersion(PcSermon s, String reason, String by) {
        int next = versions.findTopByAppClientIdAndSermonIdOrderByVersionNoDesc(s.getAppClientId(), s.getId())
                .map(x -> x.getVersionNo() + 1).orElse(1);
        PcSermonVersion ver = new PcSermonVersion();
        ver.setAppClientId(s.getAppClientId());
        ver.setSermonId(s.getId());
        ver.setVersionNo(next);
        ver.setReason(reason);
        ver.setCreatedBy(by);
        ver.setSnapshotJson(snapshot(s));
        return versions.save(ver);
    }

    private String snapshot(PcSermon s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", s.getTitle());
        m.put("subject", s.getSubject());
        m.put("mainRef", s.getMainRef());
        m.put("status", s.getStatus());
        m.put("visibility", s.getVisibility());
        m.put("preachDate", iso(s.getPreachDate()));
        m.put("preacherName", s.getPreacherName());
        m.put("seriesId", s.getSeriesId());
        m.put("estMinutes", s.getEstMinutes());
        m.put("prepDeadline", iso(s.getPrepDeadline()));
        List<Map<String, Object>> secs = new ArrayList<>();
        for (PcSermonSection sec : sections.findByAppClientIdAndSermonIdOrderBySortOrderAscIdAsc(s.getAppClientId(), s.getId())) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("kind", sec.getKind());
            x.put("title", sec.getTitle());
            x.put("html", sec.getBodyHtml());
            secs.add(x);
        }
        m.put("sections", secs);
        m.put("refs", refs.findByAppClientIdAndSermonIdOrderByIdAsc(s.getAppClientId(), s.getId()).stream().map(r -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("bookNo", r.getBookNo());
            x.put("chapter", r.getChapter());
            x.put("verseFrom", r.getVerseFrom());
            x.put("verseTo", r.getVerseTo());
            x.put("translation", r.getTranslation());
            x.put("role", r.getRefRole());
            return x;
        }).toList());
        m.put("tags", tagNames(s.getAppClientId(), s.getId()));
        try {
            return json.writeValueAsString(m);
        } catch (Exception e) {
            throw new IllegalStateException("Sermon snapshot could not be written", e);
        }
    }

    private boolean autosaveVersionDue(String cid, Long sermonId) {
        return versions.findTopByAppClientIdAndSermonIdOrderByVersionNoDesc(cid, sermonId)
                .map(last -> last.getCreatedAt() == null
                        || last.getCreatedAt().isBefore(LocalDateTime.now().minusMinutes(AUTOSAVE_VERSION_MINUTES)))
                .orElse(true);
    }

    /** Keeps the newest {@value #AUTOSAVE_KEEP} autosaves plus the newest autosave of each day; manual saves are kept. */
    private void pruneAutosaves(String cid, Long sermonId) {
        List<PcSermonVersion> all = versions.findByAppClientIdAndSermonIdOrderByVersionNoDesc(cid, sermonId);
        int autos = 0;
        Set<LocalDate> daysKept = new HashSet<>();
        for (PcSermonVersion ver : all) {
            if (!"AUTOSAVE".equals(ver.getReason())) continue;
            autos++;
            LocalDate day = ver.getCreatedAt() == null ? null : ver.getCreatedAt().toLocalDate();
            boolean firstOfDay = day != null && daysKept.add(day);
            if (autos > AUTOSAVE_KEEP && !firstOfDay) versions.delete(ver);
        }
    }

    public List<Map<String, Object>> versions(PastorViewer v, Long id) {
        return inTx(() -> {
            ownedOr404(v, id, false);
            return versions.findByAppClientIdAndSermonIdOrderByVersionNoDesc(v.clientId(), id).stream().map(ver -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", ver.getId());
                m.put("versionNo", ver.getVersionNo());
                m.put("reason", ver.getReason());
                m.put("createdBy", ver.getCreatedBy());
                m.put("createdAt", ver.getCreatedAt() == null ? null : ver.getCreatedAt().toString());
                return m;
            }).toList();
        });
    }

    /** One saved version's content, for preview before restoring (owner only). */
    public Map<String, Object> version(PastorViewer v, Long id, Long versionId) {
        return inTx(() -> {
            ownedOr404(v, id, false);
            PcSermonVersion ver = versions.findByIdAndAppClientIdAndSermonId(versionId, v.clientId(), id)
                    .orElseThrow(() -> new PastorException(404, "NOT_FOUND", "That version was not found."));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ver.getId());
            m.put("versionNo", ver.getVersionNo());
            m.put("reason", ver.getReason());
            m.put("createdAt", ver.getCreatedAt() == null ? null : ver.getCreatedAt().toString());
            m.put("snapshot", readSnapshot(ver.getSnapshotJson()));
            return m;
        });
    }

    private Map<String, Object> readSnapshot(String s) {
        try {
            return json.readValue(s, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new PastorException(500, "VERSION_UNREADABLE", "That version could not be read.");
        }
    }

    /**
     * Restores a saved version. The current content is first kept as a version of its own, so a
     * restore can always be undone.
     */
    public Map<String, Object> restoreVersion(PastorViewer v, Long id, Long versionId) {
        return inTx(() -> {
            PcSermon s = ownedOr404(v, id, false);
            PcSermonVersion ver = versions.findByIdAndAppClientIdAndSermonId(versionId, v.clientId(), id)
                    .orElseThrow(() -> new PastorException(404, "NOT_FOUND", "That version was not found."));
            Map<String, Object> snap = new LinkedHashMap<>(readSnapshot(ver.getSnapshotJson()));
            addVersion(s, "RESTORE", v.name());
            String st = str(snap.get("status"));
            snap.put("status", EDITABLE_STATUSES.contains(st) ? st : PcSermon.STATUS_DRAFT);
            Long seriesId = longOrNull(snap.get("seriesId"));
            if (seriesId != null && series.findByIdAndAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(seriesId, v.clientId(), v.loginId()).isEmpty())
                snap.put("seriesId", null);
            Parsed p = parse(v, snap);
            if (PcSermon.STATUS_ARCHIVED.equals(s.getStatus())) { s.setArchivedAt(null); s.setStatusBeforeArchive(null); }
            apply(v, s, p);
            PcSermon saved = sermons.saveAndFlush(s);
            writeSections(v, saved, p.sections == null ? List.of() : p.sections);
            writeRefs(v, saved.getId(), p.refs == null ? List.of() : p.refs);
            writeTags(v, saved.getId(), p.tags == null ? List.of() : p.tags);
            return document(v, sermons.findByIdAndAppClientId(saved.getId(), v.clientId()).orElseThrow());
        });
    }

    /* ═══ series ═════════════════════════════════════════════════════════════ */

    public List<Map<String, Object>> seriesList(PastorViewer v) {
        return series.findByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullOrderByNameAsc(v.clientId(), v.loginId())
                .stream().map(SermonService::seriesMap).toList();
    }

    static Map<String, Object> seriesMap(PcSeries s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("name", s.getName());
        m.put("description", s.getDescription());
        m.put("startDate", iso(s.getStartDate()));
        m.put("endDate", iso(s.getEndDate()));
        return m;
    }

    public Map<String, Object> saveSeries(PastorViewer v, Long id, Map<String, Object> body) {
        String name = limit(str(body.get("name")), 200, "Series name");
        if (name.isBlank()) throw PastorException.bad("Please give the series a name.");
        LocalDate start = dateOrNull(body.get("startDate"), "Start date");
        LocalDate end = dateOrNull(body.get("endDate"), "End date");
        if (start != null && end != null && end.isBefore(start)) throw PastorException.bad("The end date is before the start date.");
        String desc = limit(str(body.get("description")), 2000, "Description");
        return inTx(() -> {
            PcSeries s;
            if (id == null) {
                s = new PcSeries();
                s.setAppClientId(v.clientId());
                s.setOwnerLoginId(v.loginId());
            } else {
                s = series.findByIdAndAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(id, v.clientId(), v.loginId())
                        .orElseThrow(() -> new PastorException(404, "NOT_FOUND", "That series was not found."));
            }
            for (PcSeries other : series.findByAppClientIdAndOwnerLoginIdAndDeletedAtIsNullOrderByNameAsc(v.clientId(), v.loginId())) {
                if (!other.getId().equals(s.getId()) && other.getName().equalsIgnoreCase(name))
                    throw new PastorException(409, "DUPLICATE", "You already have a series called “" + other.getName() + "”.");
            }
            s.setName(name);
            s.setDescription(desc.isBlank() ? null : desc);
            s.setStartDate(start);
            s.setEndDate(end);
            return seriesMap(series.saveAndFlush(s));
        });
    }

    /** Removes a series; its sermons are kept and simply no longer belong to a series. */
    public Map<String, Object> deleteSeries(PastorViewer v, Long id) {
        return inTx(() -> {
            PcSeries s = series.findByIdAndAppClientIdAndOwnerLoginIdAndDeletedAtIsNull(id, v.clientId(), v.loginId())
                    .orElseThrow(() -> new PastorException(404, "NOT_FOUND", "That series was not found."));
            s.setDeletedAt(LocalDateTime.now());
            series.save(s);
            int cleared = 0;
            for (PcSermon sermon : sermons.findByAppClientIdAndOwnerLoginIdAndSeriesId(v.clientId(), v.loginId(), id)) {
                sermon.setSeriesId(null);
                sermons.save(sermon);
                cleared++;
            }
            return Map.<String, Object>of("deleted", true, "sermonsUnlinked", cleared);
        });
    }

    /* ═══ helpers ════════════════════════════════════════════════════════════ */

    static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    static String limit(String s, int max, String label) {
        if (s.length() > max) throw PastorException.bad(label + " can be at most " + max + " characters.");
        return s;
    }

    private static String limitSilently(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static String iso(LocalDate d) {
        return d == null ? null : d.toString();
    }

    static Long longOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equals(s)) return null;
        try { return Long.valueOf(s); } catch (NumberFormatException e) { return null; }
    }

    static Integer intOrNull(Object o, String label) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty() || "null".equals(s)) return null;
        try { return Integer.valueOf(s); } catch (NumberFormatException e) { throw PastorException.bad(label + " must be a whole number."); }
    }

    static LocalDate dateOrNull(Object o, String label) {
        String s = str(o);
        if (s.isEmpty() || "null".equals(s)) return null;
        try {
            LocalDate d = LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
            if (d.getYear() < 1900 || d.getYear() > 2200) throw PastorException.bad(label + " is not a valid date.");
            return d;
        } catch (DateTimeParseException e) {
            throw PastorException.bad(label + " is not a valid date.");
        }
    }

    /** Distinct values in order (used by the library service). */
    static <T> List<T> distinct(List<T> in) {
        return new ArrayList<>(new LinkedHashSet<>(in));
    }
}
