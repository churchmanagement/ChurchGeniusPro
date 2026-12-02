package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.hibernate.ChurchEvent;
import com.churchgeniuspro.hibernate.Meeting;
import com.churchgeniuspro.hibernate.MeetingSkipDate;
import com.churchgeniuspro.pastor.PastorException;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.util.BibleBooks;
import com.churchgeniuspro.repository.ChurchEventRepository;
import com.churchgeniuspro.repository.MeetingRepository;
import com.churchgeniuspro.repository.MeetingSkipDateRepository;
import com.churchgeniuspro.util.MeetingRecurrence;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Preaching calendar, scheduling a sermon against a church event or meeting occurrence, the book
 * library and the data behind the PDF/print layouts (Pastor's Corner Phase D).
 *
 * <p>Every query carries the church id from the session; sermons, books and notes are private to
 * the owning login (shared sermons are readable, never changeable, by others with the permission).
 */
@Service
public class PastorPlanningService {

    static final int MAX_RANGE_DAYS = 400;

    private final NamedParameterJdbcTemplate jdbc;
    private final ChurchEventRepository events;
    private final MeetingRepository meetings;
    private final MeetingSkipDateRepository skips;
    private final SermonService sermons;
    private final BibleService bible;

    public PastorPlanningService(NamedParameterJdbcTemplate jdbc, ChurchEventRepository events, MeetingRepository meetings,
                                 MeetingSkipDateRepository skips, SermonService sermons, BibleService bible) {
        this.jdbc = jdbc;
        this.events = events;
        this.meetings = meetings;
        this.skips = skips;
        this.sermons = sermons;
        this.bible = bible;
    }

    public static LocalDate parseDate(String s, String label) { return date(s, label); }

    static LocalDate date(String s, String label) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDate.parse(s.trim()); } catch (Exception e) { throw PastorException.bad(label + " must be a date (YYYY-MM-DD)."); }
    }

    private static MapSqlParameterSource p(PastorViewer v) {
        return new MapSqlParameterSource("cid", v.clientId()).addValue("me", v.loginId());
    }

    private static void range(LocalDate from, LocalDate to) {
        if (from == null || to == null) throw PastorException.bad("Choose a start and an end date.");
        if (to.isBefore(from)) throw PastorException.bad("The end date is before the start date.");
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) throw PastorException.bad("Choose a range of at most " + MAX_RANGE_DAYS + " days.");
    }

    /* ═══ calendar ═══════════════════════════════════════════════════════════ */

    /**
     * Sermons (by preaching date or preparation deadline) plus — only when the viewer may open those
     * pages — the church's events and meeting occurrences in the range.
     */
    public Map<String, Object> calendar(PastorViewer v, LocalDate from, LocalDate to, boolean showEvents, boolean showMeetings) {
        range(from, to);
        MapSqlParameterSource p = p(v).addValue("f", from).addValue("t", to);
        String access = SermonLibraryService.accessSql(v, "all");
        List<Map<String, Object>> list = jdbc.query("SELECT s.id, s.title, s.status, s.preach_date, s.prep_deadline, s.main_ref, s.owner_login_id,"
                + " s.owner_name, s.event_id, s.meeting_id, s.occurrence_date FROM pc_sermon s WHERE s.app_client_id = :cid AND " + access
                + " AND s.deleted_at IS NULL AND ((s.preach_date BETWEEN :f AND :t) OR (s.prep_deadline BETWEEN :f AND :t))"
                + " ORDER BY s.preach_date NULLS LAST, s.id LIMIT 500", p, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("title", rs.getString("title"));
            m.put("status", rs.getString("status"));
            m.put("preachDate", str(rs.getObject("preach_date", LocalDate.class)));
            m.put("prepDeadline", str(rs.getObject("prep_deadline", LocalDate.class)));
            m.put("mainRef", rs.getString("main_ref"));
            m.put("mine", Objects.equals(rs.getLong("owner_login_id"), v.loginId()));
            m.put("ownerName", rs.getString("owner_name"));
            m.put("eventId", rs.getObject("event_id"));
            m.put("meetingId", rs.getObject("meeting_id"));
            m.put("occurrenceDate", str(rs.getObject("occurrence_date", LocalDate.class)));
            return m;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("sermons", list);
        out.put("targets", targets(v, from, to, showEvents, showMeetings));
        return out;
    }

    /** Events and meeting occurrences in the range that a sermon can be linked to. */
    public List<Map<String, Object>> targets(PastorViewer v, LocalDate from, LocalDate to, boolean showEvents, boolean showMeetings) {
        range(from, to);
        List<Map<String, Object>> out = new ArrayList<>();
        if (showEvents) {
            for (ChurchEvent e : events.findByAppClientIdAndDeleteFlagFalseOrderByCreatedDateDesc(v.clientId())) {
                if (e.getEventDate() == null || e.getEventDate().isBefore(from) || e.getEventDate().isAfter(to)) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kind", "EVENT");
                m.put("id", e.getId());
                m.put("name", e.getEventName());
                m.put("date", e.getEventDate().toString());
                m.put("time", e.getStartTime());
                out.add(m);
            }
        }
        if (showMeetings) {
            List<Meeting> ms = meetings.findAllActiveByAppUserOrderByDateAsc(v.clientId());
            Map<Integer, Set<LocalDate>> skipped = new HashMap<>();
            if (!ms.isEmpty()) {
                List<Integer> ids = ms.stream().map(Meeting::getId).toList();
                for (MeetingSkipDate s : skips.findByMeetingIdIn(ids)) {
                    if (v.clientId().equals(s.getAppClientId())) skipped.computeIfAbsent(s.getMeetingId(), k -> new HashSet<>()).add(s.getSkipDate());
                }
            }
            int days = (int) ChronoUnit.DAYS.between(from, to);
            for (Meeting m : ms) {
                if (!v.clientId().equals(m.getAppClientId())) continue;
                String name = m.getMeetingType() != null ? m.getMeetingType().getTypeName() : "Meeting";
                for (LocalDate d : MeetingRecurrence.listOccurrences(m, from, 120, days)) {
                    if (skipped.getOrDefault(m.getId(), Set.of()).contains(d)) continue;
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("kind", "MEETING");
                    x.put("id", m.getId());
                    x.put("name", name);
                    x.put("date", d.toString());
                    x.put("time", m.getStartTime());
                    out.add(x);
                }
            }
        }
        out.sort(Comparator.comparing(m -> (String) m.get("date")));
        return out;
    }

    /**
     * Sets a sermon's preaching date and, optionally, links it to one church event or one meeting
     * occurrence (verified to belong to this church) and a preparation deadline. Owner only.
     */
    public Map<String, Object> schedule(PastorViewer v, long sermonId, Map<String, Object> body, boolean mayEvents, boolean mayMeetings) {
        Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p(v).addValue("id", sermonId), Integer.class);
        if (own == null || own == 0) {
            Integer readable = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon s WHERE s.id = :id AND s.app_client_id = :cid AND s.deleted_at IS NULL AND "
                    + SermonLibraryService.accessSql(v, "all"), p(v).addValue("id", sermonId), Integer.class);
            throw readable != null && readable > 0 ? PastorException.ownerOnly() : PastorException.notFound();
        }
        LocalDate preach = date(s(body.get("preachDate")), "Preaching date");
        LocalDate deadline = date(s(body.get("prepDeadline")), "Preparation deadline");
        LocalDate occurrence = date(s(body.get("occurrenceDate")), "Occurrence date");
        Long eventId = lng(body.get("eventId"));
        Long meetingId = lng(body.get("meetingId"));
        if (eventId != null && meetingId != null) throw PastorException.bad("Link the sermon to an event or a meeting, not both.");
        if (deadline != null && preach != null && deadline.isAfter(preach)) throw PastorException.bad("The preparation deadline must be on or before the preaching date.");
        if (eventId != null) {
            if (!mayEvents) throw new PastorException(403, "EVENTS_DENIED", "Your login cannot open Events, so a sermon cannot be linked to one.");
            ChurchEvent e = events.findByAppClientIdAndDeleteFlagFalseOrderByCreatedDateDesc(v.clientId()).stream()
                    .filter(x -> x.getId() != null && x.getId().longValue() == eventId).findFirst().orElse(null);
            if (e == null || !v.clientId().equals(e.getAppClientId())) throw PastorException.bad("That event was not found.");
            if (preach == null) preach = e.getEventDate();
            occurrence = null;
        }
        if (meetingId != null) {
            if (!mayMeetings) throw new PastorException(403, "MEETINGS_DENIED", "Your login cannot open Meetings, so a sermon cannot be linked to one.");
            Meeting m = meetings.findAllActiveByAppUserOrderByDateAsc(v.clientId()).stream()
                    .filter(x -> x.getId() != null && x.getId().longValue() == meetingId).findFirst().orElse(null);
            if (m == null || !v.clientId().equals(m.getAppClientId())) throw PastorException.bad("That meeting was not found.");
            if (occurrence == null) occurrence = preach;
            if (occurrence == null || !MeetingRecurrence.occursOn(m, occurrence)) throw PastorException.bad("The meeting does not take place on that date.");
            if (preach == null) preach = occurrence;
        }
        jdbc.update("UPDATE pc_sermon SET preach_date = :pd, prep_deadline = :dl, event_id = :ev, meeting_id = :mt, occurrence_date = :oc,"
                        + " updated_at = CURRENT_TIMESTAMP, row_version = row_version + 1 WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me",
                p(v).addValue("id", sermonId).addValue("pd", preach).addValue("dl", deadline).addValue("ev", eventId)
                        .addValue("mt", meetingId).addValue("oc", occurrence));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("preachDate", str(preach));
        out.put("prepDeadline", str(deadline));
        out.put("eventId", eventId);
        out.put("meetingId", meetingId);
        out.put("occurrenceDate", str(occurrence));
        out.put("rowVersion", jdbc.queryForObject("SELECT row_version FROM pc_sermon WHERE id = :id AND app_client_id = :cid", p(v).addValue("id", sermonId), Long.class));
        return out;
    }

    /* ═══ book library (private to the login) ════════════════════════════════ */

    public List<Map<String, Object>> books(PastorViewer v, String q) {
        String like = q == null || q.isBlank() ? null : "%" + SermonLibraryService.likeEscape(q.trim().toLowerCase(Locale.ROOT)) + "%";
        return jdbc.query("SELECT b.id, b.title, b.author, b.publisher, b.isbn, b.category, b.link, b.notes,"
                        + " (SELECT COUNT(*) FROM pc_book_note n WHERE n.book_id = b.id AND n.app_client_id = b.app_client_id) AS note_count,"
                        + " (SELECT COUNT(*) FROM pc_sermon_book sb WHERE sb.book_id = b.id AND sb.app_client_id = b.app_client_id) AS sermon_count"
                        + " FROM pc_book b WHERE b.app_client_id = :cid AND b.owner_login_id = :me AND b.deleted_at IS NULL"
                        + (like == null ? "" : " AND (LOWER(b.title) LIKE :q ESCAPE '!' OR LOWER(COALESCE(b.author,'')) LIKE :q ESCAPE '!' OR LOWER(COALESCE(b.category,'')) LIKE :q ESCAPE '!')")
                        + " ORDER BY LOWER(b.title) LIMIT 1000",
                p(v).addValue("q", like), (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    for (String c : List.of("title", "author", "publisher", "isbn", "category", "link", "notes")) m.put(c, rs.getString(c));
                    m.put("noteCount", rs.getInt("note_count"));
                    m.put("sermonCount", rs.getInt("sermon_count"));
                    return m;
                });
    }

    public Map<String, Object> saveBook(PastorViewer v, Long id, Map<String, Object> body) {
        String title = lim(s(body.get("title")), 300, "Title");
        if (title.isEmpty()) throw PastorException.bad("The title is required.");
        String link = lim(s(body.get("link")), 500, "Link");
        if (!link.isEmpty() && !link.matches("(?i)^https?://.+")) throw PastorException.bad("The link must start with http:// or https://.");
        MapSqlParameterSource p = p(v).addValue("title", title).addValue("author", nz(lim(s(body.get("author")), 200, "Author")))
                .addValue("pub", nz(lim(s(body.get("publisher")), 200, "Publisher"))).addValue("isbn", nz(lim(s(body.get("isbn")), 20, "ISBN")))
                .addValue("cat", nz(lim(s(body.get("category")), 100, "Category"))).addValue("link", nz(link))
                .addValue("notes", nz(lim(s(body.get("notes")), 20000, "Notes")));
        if (id == null) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pc_book WHERE app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL", p, Integer.class);
            if (n != null && n >= 2000) throw PastorException.bad("You can keep at most 2,000 books.");
            jdbc.update("INSERT INTO pc_book (app_client_id, owner_login_id, title, author, publisher, isbn, category, link, notes, created_at, updated_at)"
                    + " VALUES (:cid, :me, :title, :author, :pub, :isbn, :cat, :link, :notes, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", p);
            return Map.of("saved", true);
        }
        int n = jdbc.update("UPDATE pc_book SET title = :title, author = :author, publisher = :pub, isbn = :isbn, category = :cat, link = :link,"
                + " notes = :notes, updated_at = CURRENT_TIMESTAMP WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p.addValue("id", id));
        if (n == 0) throw new PastorException(404, "NOT_FOUND", "That book was not found.");
        return Map.of("saved", true, "id", id);
    }

    public Map<String, Object> deleteBook(PastorViewer v, long id) {
        int n = jdbc.update("UPDATE pc_book SET deleted_at = CURRENT_TIMESTAMP WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p(v).addValue("id", id));
        if (n == 0) throw new PastorException(404, "NOT_FOUND", "That book was not found.");
        jdbc.update("DELETE FROM pc_sermon_book WHERE book_id = :id AND app_client_id = :cid", p(v).addValue("id", id));
        return Map.of("deleted", true);
    }

    private void ownBook(PastorViewer v, long bookId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pc_book WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p(v).addValue("id", bookId), Integer.class);
        if (n == null || n == 0) throw new PastorException(404, "NOT_FOUND", "That book was not found.");
    }

    public Map<String, Object> bookDetail(PastorViewer v, long bookId) {
        ownBook(v, bookId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("book", books(v, null).stream().filter(b -> Objects.equals(b.get("id"), bookId)).findFirst().orElse(Map.of()));
        out.put("notes", jdbc.query("SELECT id, page, note, created_at FROM pc_book_note WHERE app_client_id = :cid AND book_id = :b ORDER BY created_at DESC, id DESC LIMIT 1000",
                p(v).addValue("b", bookId), (rs, i) -> Map.of("id", rs.getLong(1), "page", s(rs.getString(2)), "note", rs.getString(3),
                        "createdAt", String.valueOf(rs.getTimestamp(4)))));
        out.put("sermons", jdbc.query("SELECT s.id, s.title, s.preach_date, sb.pages FROM pc_sermon_book sb JOIN pc_sermon s ON s.id = sb.sermon_id AND s.app_client_id = sb.app_client_id"
                        + " WHERE sb.app_client_id = :cid AND sb.book_id = :b AND s.owner_login_id = :me AND s.deleted_at IS NULL ORDER BY s.preach_date DESC NULLS LAST",
                p(v).addValue("b", bookId), (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("title", rs.getString(2));
                    m.put("preachDate", str(rs.getObject(3, LocalDate.class)));
                    m.put("pages", s(rs.getString(4)));
                    return m;
                }));
        return out;
    }

    public Map<String, Object> addNote(PastorViewer v, long bookId, Map<String, Object> body) {
        ownBook(v, bookId);
        String note = lim(s(body.get("note")), 20000, "Note");
        if (note.isEmpty()) throw PastorException.bad("Write the note first.");
        jdbc.update("INSERT INTO pc_book_note (app_client_id, book_id, page, note, created_at) VALUES (:cid, :b, :page, :note, CURRENT_TIMESTAMP)",
                p(v).addValue("b", bookId).addValue("page", nz(lim(s(body.get("page")), 40, "Page"))).addValue("note", note));
        return Map.of("saved", true);
    }

    public Map<String, Object> deleteNote(PastorViewer v, long bookId, long noteId) {
        ownBook(v, bookId);
        int n = jdbc.update("DELETE FROM pc_book_note WHERE id = :id AND book_id = :b AND app_client_id = :cid", p(v).addValue("id", noteId).addValue("b", bookId));
        if (n == 0) throw new PastorException(404, "NOT_FOUND", "That note was not found.");
        return Map.of("deleted", true);
    }

    /** Links (or, with {@code linked=false}, unlinks) one of the viewer's books to one of their own sermons. */
    public Map<String, Object> linkBook(PastorViewer v, long sermonId, long bookId, String pages, boolean linked) {
        ownBook(v, bookId);
        Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE id = :id AND app_client_id = :cid AND owner_login_id = :me AND deleted_at IS NULL",
                p(v).addValue("id", sermonId), Integer.class);
        if (own == null || own == 0) throw PastorException.ownerOnly();
        MapSqlParameterSource p = p(v).addValue("s", sermonId).addValue("b", bookId);
        jdbc.update("DELETE FROM pc_sermon_book WHERE sermon_id = :s AND book_id = :b AND app_client_id = :cid", p);
        if (linked) jdbc.update("INSERT INTO pc_sermon_book (app_client_id, sermon_id, book_id, pages) VALUES (:cid, :s, :b, :pg)",
                p.addValue("pg", nz(lim(s(pages), 200, "Pages"))));
        return Map.of("linked", linked);
    }

    public List<Map<String, Object>> sermonBooks(PastorViewer v, long sermonId) {
        return jdbc.query("SELECT b.id, b.title, b.author, sb.pages FROM pc_sermon_book sb JOIN pc_book b ON b.id = sb.book_id AND b.app_client_id = sb.app_client_id"
                        + " JOIN pc_sermon s ON s.id = sb.sermon_id AND s.app_client_id = sb.app_client_id"
                        + " WHERE sb.app_client_id = :cid AND sb.sermon_id = :s AND b.deleted_at IS NULL AND b.owner_login_id = :me AND s.owner_login_id = :me ORDER BY LOWER(b.title)",
                p(v).addValue("s", sermonId), (rs, i) -> Map.of("id", rs.getLong(1), "title", rs.getString(2), "author", s(rs.getString(3)), "pages", s(rs.getString(4))));
    }

    /* ═══ export (PDF / print layouts) ═══════════════════════════════════════ */

    /** The sermon as the viewer may read it, with verse text for each reference (from the bundled Bible). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> exportData(PastorViewer v, long sermonId) {
        Map<String, Object> doc = new LinkedHashMap<>(sermons.get(v, sermonId));
        List<Map<String, Object>> refsOut = new ArrayList<>();
        Object refs = doc.get("refs");
        if (refs instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> r)) continue;
                Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) r);
                BibleBooks.Ref ref = BibleBooks.parse(s(m.get("label")).isEmpty() ? s(m.get("ref")) : s(m.get("label")));
                String tr = s(m.get("translation")).isEmpty() ? "KJV" : s(m.get("translation"));
                if (ref != null && ref.verseFrom() != null) {
                    try { m.put("text", bible.text(ref, tr)); m.put("translation", tr); } catch (PastorException ignored) { m.put("text", ""); }
                }
                refsOut.add(m);
            }
        }
        doc.put("refsWithText", refsOut);
        if (Boolean.TRUE.equals(doc.get("mine"))) doc.put("books", sermonBooks(v, sermonId));
        doc.put("bibleNotice", "Scripture text: public-domain translations (KJV, WEB, ASV).");
        return doc;
    }

    /* ═══ helpers ════════════════════════════════════════════════════════════ */

    static String s(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
    static String str(LocalDate d) { return d == null ? null : d.toString(); }
    static String nz(String x) { return x == null || x.isEmpty() ? null : x; }
    static Long lng(Object o) {
        String x = s(o);
        if (x.isEmpty()) return null;
        try { return Long.valueOf(x); } catch (NumberFormatException e) { throw PastorException.bad("Invalid id."); }
    }
    static String lim(String x, int max, String label) {
        if (x.length() > max) throw PastorException.bad(label + " can be at most " + max + " characters.");
        return x;
    }
}
