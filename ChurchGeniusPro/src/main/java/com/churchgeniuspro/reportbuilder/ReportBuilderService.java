package com.churchgeniuspro.reportbuilder;

import com.churchgeniuspro.reportbuilder.ReportPeriods.Range;
import com.churchgeniuspro.repository.ExpenseRepository;
import com.churchgeniuspro.repository.IncomeRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Report Builder (2026-12-08): one of five reports for any period, optionally beside a
 * comparison period, as rows ready for the screen and for Excel.
 *
 * <p>Read-only. The income and expense figures come from the same range queries the
 * Financial Report uses ({@code reportFinancialIncomeInRange},
 * {@code reportFinancialExpenseWithPurposeInRange}), so a calendar year here equals that
 * report to the cent. Attendance counts check-ins the way the Ministry Report does (status
 * empty, PRESENT or LATE). Every query is scoped to the church passed in.
 */
@Service
public class ReportBuilderService {

    /** The reports on offer. {@code finance} ones need Accounting → Report; the other needs Attendance. */
    public enum Kind {
        INCOME("income", "Income by category and fund", true, true),
        EXPENSE("expense", "Expenses by category and purpose", true, true),
        SUMMARY("summary", "Income and expense summary", true, true),
        INCOME_MONTHLY("income_monthly", "Income by month", true, true),
        ATTENDANCE("attendance", "Attendance by service", false, false);

        public final String key, title;
        public final boolean finance, money;
        Kind(String key, String title, boolean finance, boolean money) { this.key = key; this.title = title; this.finance = finance; this.money = money; }

        public static Kind of(String key) {
            for (Kind k : values()) if (k.key.equalsIgnoreCase(key == null ? "" : key.trim())) return k;
            throw new IllegalArgumentException("Unknown report.");
        }
    }

    /** One line of a report. {@code level}: group (a subtotal heading), item, or total. */
    public record Line(String level, String label, BigDecimal current, BigDecimal previous) {
        public BigDecimal change() { return previous == null ? null : current.subtract(previous); }
        /** Percent change to one decimal; null when there is nothing to compare with. */
        public BigDecimal percent() {
            if (previous == null || previous.signum() == 0) return null;
            return current.subtract(previous).multiply(BigDecimal.valueOf(100)).divide(previous.abs(), 1, RoundingMode.HALF_UP);
        }
    }

    /** A finished report. {@code compare} is null when no comparison was asked for. */
    public record Report(Kind kind, Range period, Range compare, List<Line> lines) {}

    static final String INCOME_BY_MONTH = "SELECT EXTRACT(YEAR FROM i.income_date) AS y, EXTRACT(MONTH FROM i.income_date) AS m, SUM(i.amount) AS total "
            + "FROM income i WHERE i.delete_flag = false AND i.app_client_id = :cid AND i.income_date >= :from AND i.income_date < :to "
            + "GROUP BY 1, 2 ORDER BY 1, 2";

    static final String ATTENDANCE_BY_SERVICE = "SELECT COALESCE(NULLIF(TRIM(ar.service_type), ''), 'No service recorded') AS service, COUNT(*) AS n "
            + "FROM attendance_record ar WHERE ar.client_id = :cid AND ar.delete_flag = false "
            + "AND (ar.status IS NULL OR ar.status IN ('PRESENT', 'LATE')) AND ar.attendance_date >= :from AND ar.attendance_date < :to "
            + "GROUP BY 1 ORDER BY 1";

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    private final IncomeRepository income;
    private final ExpenseRepository expense;
    private final NamedParameterJdbcTemplate jdbc;

    public ReportBuilderService(IncomeRepository income, ExpenseRepository expense, NamedParameterJdbcTemplate jdbc) {
        this.income = income;
        this.expense = expense;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Report build(String clientId, Kind kind, Range period, Range compare) {
        if (clientId == null || clientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
        List<Line> lines = switch (kind) {
            case INCOME -> grouped(incomeRows(clientId, period), compare == null ? null : incomeRows(clientId, compare), compare != null, "Total income");
            case EXPENSE -> grouped(expenseRows(clientId, period), compare == null ? null : expenseRows(clientId, compare), compare != null, "Total expenses");
            case SUMMARY -> summary(clientId, period, compare);
            case INCOME_MONTHLY -> monthly(clientId, period, compare);
            case ATTENDANCE -> flat(attendance(clientId, period), compare == null ? null : attendance(clientId, compare), compare != null, "Total check-ins");
        };
        return new Report(kind, period, compare, lines);
    }

    // ---------------------------------------------------------------- data

    private static BigDecimal bd(Object o) { return o == null ? BigDecimal.ZERO : new BigDecimal(o.toString()); }
    private static String s(Object o) { return o == null || o.toString().isBlank() ? "(none)" : o.toString(); }

    /** group → item → amount, in name order. */
    private static Map<String, Map<String, BigDecimal>> nest(List<Object[]> rows) {
        Map<String, Map<String, BigDecimal>> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Object[] r : rows) {
            out.computeIfAbsent(s(r[0]), k -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER)).merge(s(r[1]), bd(r[2]), BigDecimal::add);
        }
        return out;
    }

    private Map<String, Map<String, BigDecimal>> incomeRows(String cid, Range r) {
        return nest(income.reportFinancialIncomeInRange(Date.valueOf(r.from()), Date.valueOf(r.toExclusive()), cid));
    }

    private Map<String, Map<String, BigDecimal>> expenseRows(String cid, Range r) {
        return nest(expense.reportFinancialExpenseWithPurposeInRange(Date.valueOf(r.from()), Date.valueOf(r.toExclusive()), cid));
    }

    private MapSqlParameterSource params(String cid, Range r) {
        return new MapSqlParameterSource().addValue("cid", cid).addValue("from", Date.valueOf(r.from())).addValue("to", Date.valueOf(r.toExclusive()));
    }

    private Map<String, BigDecimal> attendance(String cid, Range r) {
        Map<String, BigDecimal> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        jdbc.query(ATTENDANCE_BY_SERVICE, params(cid, r), rs -> { out.merge(rs.getString(1), BigDecimal.valueOf(rs.getLong(2)), BigDecimal::add); });
        return out;
    }

    private Map<YearMonth, BigDecimal> incomeByMonth(String cid, Range r) {
        Map<YearMonth, BigDecimal> out = new LinkedHashMap<>();
        jdbc.query(INCOME_BY_MONTH, params(cid, r), rs -> { out.put(YearMonth.of(rs.getInt(1), rs.getInt(2)), rs.getBigDecimal(3)); });
        return out;
    }

    // ---------------------------------------------------------------- shaping

    private static BigDecimal sum(Map<String, BigDecimal> m) {
        return m == null ? BigDecimal.ZERO : m.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Groups with a subtotal line, their items, and a grand total. A name in either period gets a line. */
    static List<Line> grouped(Map<String, Map<String, BigDecimal>> cur, Map<String, Map<String, BigDecimal>> prev, boolean comparing, String totalLabel) {
        Map<String, Map<String, BigDecimal>> p = prev == null ? Map.of() : prev;
        TreeMap<String, Boolean> groups = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        cur.keySet().forEach(k -> groups.put(k, true));
        p.keySet().forEach(k -> groups.put(k, true));
        List<Line> out = new ArrayList<>();
        BigDecimal totalCur = BigDecimal.ZERO, totalPrev = BigDecimal.ZERO;
        for (String g : groups.keySet()) {
            Map<String, BigDecimal> c = cur.getOrDefault(g, Map.of()), q = p.getOrDefault(g, Map.of());
            out.add(new Line("group", g, sum(c), comparing ? sum(q) : null));
            TreeMap<String, Boolean> items = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            c.keySet().forEach(k -> items.put(k, true));
            q.keySet().forEach(k -> items.put(k, true));
            for (String i : items.keySet()) {
                out.add(new Line("item", i, c.getOrDefault(i, BigDecimal.ZERO), comparing ? q.getOrDefault(i, BigDecimal.ZERO) : null));
            }
            totalCur = totalCur.add(sum(c));
            totalPrev = totalPrev.add(sum(q));
        }
        out.add(new Line("total", totalLabel, totalCur, comparing ? totalPrev : null));
        return out;
    }

    static List<Line> flat(Map<String, BigDecimal> cur, Map<String, BigDecimal> prev, boolean comparing, String totalLabel) {
        Map<String, BigDecimal> p = prev == null ? Map.of() : prev;
        TreeMap<String, Boolean> names = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        cur.keySet().forEach(k -> names.put(k, true));
        p.keySet().forEach(k -> names.put(k, true));
        List<Line> out = new ArrayList<>();
        for (String n : names.keySet()) {
            out.add(new Line("item", n, cur.getOrDefault(n, BigDecimal.ZERO), comparing ? p.getOrDefault(n, BigDecimal.ZERO) : null));
        }
        out.add(new Line("total", totalLabel, sum(cur), comparing ? sum(p) : null));
        return out;
    }

    private static BigDecimal grand(Map<String, Map<String, BigDecimal>> m) {
        BigDecimal t = BigDecimal.ZERO;
        for (Map<String, BigDecimal> g : m.values()) t = t.add(sum(g));
        return t;
    }

    private List<Line> summary(String cid, Range period, Range compare) {
        BigDecimal inc = grand(incomeRows(cid, period)), exp = grand(expenseRows(cid, period));
        BigDecimal pInc = compare == null ? null : grand(incomeRows(cid, compare));
        BigDecimal pExp = compare == null ? null : grand(expenseRows(cid, compare));
        List<Line> out = new ArrayList<>();
        out.add(new Line("item", "Total income", inc, pInc));
        out.add(new Line("item", "Total expenses", exp, pExp));
        out.add(new Line("total", "Net (income less expenses)", inc.subtract(exp), compare == null ? null : pInc.subtract(pExp)));
        return out;
    }

    /**
     * One line per calendar month of the period. With a comparison, each month sits beside the
     * month in the same position of the comparison period (first with first, and so on).
     */
    private List<Line> monthly(String cid, Range period, Range compare) {
        Map<YearMonth, BigDecimal> cur = incomeByMonth(cid, period);
        Map<YearMonth, BigDecimal> prev = compare == null ? Map.of() : incomeByMonth(cid, compare);
        List<Line> out = new ArrayList<>();
        BigDecimal totalCur = BigDecimal.ZERO, totalPrev = BigDecimal.ZERO;
        YearMonth m = YearMonth.from(period.from()), end = YearMonth.from(period.to());
        YearMonth pm = compare == null ? null : YearMonth.from(compare.from()), pEnd = compare == null ? null : YearMonth.from(compare.to());
        while (!m.isAfter(end) || (pm != null && !pm.isAfter(pEnd))) {
            boolean hasCur = !m.isAfter(end), hasPrev = pm != null && !pm.isAfter(pEnd);
            BigDecimal c = hasCur ? cur.getOrDefault(m, BigDecimal.ZERO) : BigDecimal.ZERO;
            BigDecimal p = hasPrev ? prev.getOrDefault(pm, BigDecimal.ZERO) : BigDecimal.ZERO;
            String label = (hasCur ? m.format(MONTH) : "—") + (compare == null ? "" : "  (vs " + (hasPrev ? pm.format(MONTH) : "—") + ")");
            out.add(new Line("item", label, c, compare == null ? null : p));
            totalCur = totalCur.add(c);
            totalPrev = totalPrev.add(p);
            m = m.plusMonths(1);
            if (pm != null) pm = pm.plusMonths(1);
        }
        out.add(new Line("total", "Total income", totalCur, compare == null ? null : totalPrev));
        return out;
    }
}
