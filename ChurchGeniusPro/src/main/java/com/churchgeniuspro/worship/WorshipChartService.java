package com.churchgeniuspro.worship;

import com.churchgeniuspro.hibernate.WorshipChart;
import com.churchgeniuspro.repository.WorshipChartRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Chord charts, CCLI details and the song usage report (2026-12-08).
 *
 * <p>A chart belongs to a church and a song title. Set lists store titles as text, so charts
 * and usage are matched by {@link #key(String)}: lower case, spaces collapsed, surrounding
 * punctuation ignored — "Amazing Grace", "amazing  grace" and "Amazing Grace." are one song.
 *
 * <p>Usage counts a song once per service date on which it appears on any set list (a song
 * on two groups' lists, or on both the automatic and the manual schedule, for the same date
 * is one use). It reports what was planned; nothing here talks to CCLI.
 */
@Service
public class WorshipChartService {

    public static final int MAX_CHART_CHARS = 20_000;
    public static final int MAX_REPORT_DAYS = 366 * 2;
    private static final Pattern KEY = Pattern.compile("^[A-G](#|b)?m?$");
    private static final Pattern CCLI = Pattern.compile("^\\d{1,10}$");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    public static class ChartException extends RuntimeException {
        public ChartException(String message) { super(message); }
    }

    /** Set-list lines in a date range: real songs only (no headings), live rows only. */
    static final String USAGE = "SELECT ws.song_title, ws.service_date FROM worship_song ws "
            + "WHERE ws.client_id = :cid AND ws.delete_flag = false AND ws.is_heading = false "
            + "AND ws.service_date IS NOT NULL AND ws.service_date >= :from AND ws.service_date <= :to";

    /** Titles on set lists since a date, for "songs without a chart". */
    static final String RECENT_TITLES = "SELECT DISTINCT ws.song_title FROM worship_song ws "
            + "WHERE ws.client_id = :cid AND ws.delete_flag = false AND ws.is_heading = false AND ws.service_date >= :since";

    private final WorshipChartRepository charts;
    private final NamedParameterJdbcTemplate jdbc;

    public WorshipChartService(WorshipChartRepository charts, NamedParameterJdbcTemplate jdbc) {
        this.charts = charts;
        this.jdbc = jdbc;
    }

    private static String church(String clientId) {
        if (clientId == null || clientId.isBlank()) throw new ChartException("Please sign in.");
        return clientId;
    }

    /** The matching key of a title. Empty for a blank title. */
    public static String key(String title) {
        if (title == null) return "";
        String k = title.toLowerCase(Locale.ROOT).replaceAll("[\\s\\u00A0]+", " ").trim();
        return k.replaceAll("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$", "");
    }

    private static String clean(String v, int max, String what) {
        if (v == null) return null;
        String t = v.trim();
        if (t.isEmpty()) return null;
        if (t.length() > max) throw new ChartException(what + " is too long (" + max + " characters at most).");
        return t;
    }

    public static Map<String, Object> view(WorshipChart c, boolean withChart) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId()); m.put("title", c.getTitle()); m.put("ccliNumber", c.getCcliNumber());
        m.put("author", c.getAuthor()); m.put("copyright", c.getCopyright()); m.put("defaultKey", c.getDefaultKey());
        m.put("hasChart", c.getChart() != null && !c.getChart().isBlank());
        if (withChart) m.put("chart", c.getChart());
        return m;
    }

    /** Every chart of the church (without the chart text), and recent set-list songs that have none. */
    @Transactional(readOnly = true)
    public Map<String, Object> library(String clientId, LocalDate today) {
        String cid = church(clientId);
        List<WorshipChart> all = charts.findByClientIdOrderByTitleAsc(cid);
        TreeSet<String> have = new TreeSet<>();
        all.forEach(c -> have.add(c.getTitleKey()));
        TreeMap<String, String> missing = new TreeMap<>();
        jdbc.query(RECENT_TITLES, new MapSqlParameterSource().addValue("cid", cid).addValue("since", today.minusMonths(12)), rs -> {
            String t = rs.getString(1), k = key(t);
            if (!k.isEmpty() && !have.contains(k)) missing.putIfAbsent(k, t.trim());
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("charts", all.stream().map(c -> view(c, false)).toList());
        out.put("withoutChart", new ArrayList<>(missing.values()));
        return out;
    }

    @Transactional(readOnly = true)
    public WorshipChart get(String clientId, long id) {
        return charts.findByIdAndClientId(id, church(clientId)).orElseThrow(() -> new ChartException("That song was not found."));
    }

    /** The chart for a set-list title, or null when there is none. */
    @Transactional(readOnly = true)
    public WorshipChart byTitle(String clientId, String title) {
        String k = key(title);
        return k.isEmpty() ? null : charts.findByClientIdAndTitleKey(church(clientId), k).orElse(null);
    }

    /** Creates ({@code id} null) or updates a song's chart and CCLI details. */
    @Transactional
    public WorshipChart save(String clientId, Long id, String title, String ccli, String author, String copyright, String defaultKey, String chart, String by) {
        String cid = church(clientId);
        String t = clean(title, 500, "The title");
        if (t == null || key(t).isEmpty()) throw new ChartException("Enter the song title.");
        String number = clean(ccli, 20, "The CCLI song number");
        if (number != null) {
            number = number.replaceAll("[\\s#-]", "");
            if (!CCLI.matcher(number).matches()) throw new ChartException("The CCLI song number is digits only, for example 22025.");
        }
        String k = clean(defaultKey, 8, "The key");
        if (k != null) {
            k = Character.toUpperCase(k.charAt(0)) + k.substring(1);
            if (!KEY.matcher(k).matches()) throw new ChartException("Enter the key as a note, for example G, Bb, F# or Em.");
        }
        String body = chart == null || chart.isBlank() ? null : chart.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
        if (body != null && body.length() > MAX_CHART_CHARS) throw new ChartException("The chart is too long (" + MAX_CHART_CHARS + " characters at most).");

        WorshipChart c = id == null ? new WorshipChart() : get(cid, id);
        WorshipChart same = charts.findByClientIdAndTitleKey(cid, key(t)).orElse(null);
        if (same != null && !same.getId().equals(c.getId())) throw new ChartException("There is already a song with that title.");
        c.setClientId(cid);
        c.setTitle(t);
        c.setTitleKey(key(t));
        c.setCcliNumber(number);
        c.setAuthor(clean(author, 300, "The author"));
        c.setCopyright(clean(copyright, 500, "The copyright line"));
        c.setDefaultKey(k);
        c.setChart(body);
        c.setUpdatedBy(by);
        c.setUpdatedAt(LocalDateTime.now());
        return charts.save(c);
    }

    @Transactional
    public void delete(String clientId, long id) {
        charts.delete(get(clientId, id));
    }

    // ---------------------------------------------------------------- usage report

    /** One song in the usage report. */
    public record Usage(String title, String ccliNumber, String author, String copyright, List<LocalDate> dates) {
        public int times() { return dates.size(); }
    }

    /** Songs on set lists between two dates (inclusive), most used first. */
    @Transactional(readOnly = true)
    public List<Usage> usage(String clientId, LocalDate from, LocalDate to) {
        String cid = church(clientId);
        if (from == null || to == null) throw new ChartException("Choose a start date and an end date.");
        if (to.isBefore(from)) throw new ChartException("The end date is before the start date.");
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_REPORT_DAYS) throw new ChartException("Choose a period of two years or less.");
        Map<String, String> titles = new LinkedHashMap<>();
        Map<String, TreeSet<LocalDate>> dates = new LinkedHashMap<>();
        jdbc.query(USAGE, new MapSqlParameterSource().addValue("cid", cid).addValue("from", java.sql.Date.valueOf(from)).addValue("to", java.sql.Date.valueOf(to)), rs -> {
            String t = rs.getString(1), k = key(t);
            if (k.isEmpty()) return;
            titles.putIfAbsent(k, t.trim());
            dates.computeIfAbsent(k, x -> new TreeSet<>()).add(rs.getDate(2).toLocalDate());
        });
        Map<String, WorshipChart> byKey = new LinkedHashMap<>();
        charts.findByClientIdOrderByTitleAsc(cid).forEach(c -> byKey.put(c.getTitleKey(), c));
        List<Usage> out = new ArrayList<>();
        for (Map.Entry<String, TreeSet<LocalDate>> e : dates.entrySet()) {
            WorshipChart c = byKey.get(e.getKey());
            out.add(new Usage(c != null ? c.getTitle() : titles.get(e.getKey()), c == null ? null : c.getCcliNumber(),
                    c == null ? null : c.getAuthor(), c == null ? null : c.getCopyright(), new ArrayList<>(e.getValue())));
        }
        out.sort((a, b) -> b.times() != a.times() ? Integer.compare(b.times(), a.times()) : a.title().compareToIgnoreCase(b.title()));
        return out;
    }

    public static Map<String, Object> view(Usage u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", u.title()); m.put("ccliNumber", u.ccliNumber()); m.put("author", u.author()); m.put("copyright", u.copyright());
        m.put("times", u.times()); m.put("dates", u.dates().stream().map(LocalDate::toString).toList());
        return m;
    }

    /** The usage report as an .xlsx workbook. Titles and names are text cells, never formulas. */
    public static byte[] usageWorkbook(String churchName, LocalDate from, LocalDate to, List<Usage> rows) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Song usage");
            Font bold = wb.createFont(); bold.setBold(true);
            CellStyle head = wb.createCellStyle(); head.setFont(bold);
            int r = 0;
            text(sh.createRow(r++), 0, churchName == null || churchName.isBlank() ? "Church Genius Pro" : churchName, head);
            text(sh.createRow(r++), 0, "Song usage, " + from.format(DAY) + " – " + to.format(DAY), head);
            text(sh.createRow(r++), 0, "Songs planned on worship set lists. Enter these in your CCLI reporting.", null);
            r++;
            Row h = sh.createRow(r++);
            String[] cols = { "Song title", "CCLI song number", "Author", "Copyright", "Times used", "Dates" };
            for (int i = 0; i < cols.length; i++) text(h, i, cols[i], head);
            sh.createFreezePane(0, r);
            for (Usage u : rows) {
                Row row = sh.createRow(r++);
                text(row, 0, u.title(), null);
                text(row, 1, u.ccliNumber() == null ? "" : u.ccliNumber(), null);
                text(row, 2, u.author() == null ? "" : u.author(), null);
                text(row, 3, u.copyright() == null ? "" : u.copyright(), null);
                row.createCell(4).setCellValue(u.times());
                text(row, 5, String.join(", ", u.dates().stream().map(LocalDate::toString).toList()), null);
            }
            int[] widths = { 44, 18, 30, 40, 12, 60 };
            for (int i = 0; i < widths.length; i++) sh.setColumnWidth(i, widths[i] * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not write the Excel file.", e);
        }
    }

    private static void text(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);
        if (style != null) c.setCellStyle(style);
    }
}
