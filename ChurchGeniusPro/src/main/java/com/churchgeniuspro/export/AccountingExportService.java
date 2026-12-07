package com.churchgeniuspro.export;

import com.churchgeniuspro.hibernate.AccountingExportMap;
import com.churchgeniuspro.hibernate.Expense;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.Income;
import com.churchgeniuspro.hibernate.Purpose;
import com.churchgeniuspro.hibernate.SubSource;
import com.churchgeniuspro.repository.AccountingExportMapRepository;
import com.churchgeniuspro.repository.ExpenseRepository;
import com.churchgeniuspro.repository.IncomeRepository;
import com.churchgeniuspro.repository.PurposeRepository;
import com.churchgeniuspro.repository.SubSourceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds an accounting export from a church's income and expenses (2026-12-07).
 *
 * <p>The app keeps single-entry books: an income row is "this fund received this
 * amount by this method", an expense row is "this purpose was paid this amount".
 * Accounting programs import double-entry journals, so every amount becomes two
 * sides that always balance:
 * <ul>
 *   <li>income — debit the bank account, credit the fund's income account;</li>
 *   <li>expense — debit the purpose's expense account, credit the bank account.</li>
 * </ul>
 * A negative amount (a refund or correction) goes on the opposite sides.
 *
 * <p>Two shapes: {@link Mode#DAILY} (the default) writes one journal per day for
 * income and one for expenses, totalled per account and payment method — few rows and
 * no donor names leave the app; {@link Mode#DETAIL} writes one journal per
 * transaction, with the contributor in the description.
 *
 * <p>Read-only on the books: it never changes an income or expense row. The only
 * thing it stores is the church's own account-name mapping. Every query is scoped to
 * the one {@code appClientId} it is given; deleted rows are excluded by the
 * repository finders. The file format is the {@link AccountingExportWriter}'s business.
 */
@Service
public class AccountingExportService {

    public enum Mode { DAILY, DETAIL }

    /** The longest range one export may cover. */
    public static final int MAX_DAYS = 366;
    public static final String DEFAULT_BANK_ACCOUNT = "Checking";

    private static final DateTimeFormatter COMPACT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter US = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    private final IncomeRepository incomes;
    private final ExpenseRepository expenses;
    private final SubSourceRepository funds;
    private final PurposeRepository purposes;
    private final AccountingExportMapRepository maps;
    private final Map<String, AccountingExportWriter> writers = new LinkedHashMap<>();

    public AccountingExportService(IncomeRepository incomes, ExpenseRepository expenses,
                                   SubSourceRepository funds, PurposeRepository purposes,
                                   AccountingExportMapRepository maps, List<AccountingExportWriter> writers) {
        this.incomes = incomes;
        this.expenses = expenses;
        this.funds = funds;
        this.purposes = purposes;
        this.maps = maps;
        for (AccountingExportWriter w : writers) this.writers.put(w.id(), w);
    }

    /** What an export contains, for the preview and for the download. */
    public record Result(List<JournalEntry> entries, BigDecimal incomeTotal, BigDecimal expenseTotal,
                         int incomeCount, int expenseCount, List<String> defaultedAccounts) {
        public int rows() { return entries.stream().mapToInt(e -> e.lines().size()).sum(); }
        public boolean balanced() { return entries.stream().allMatch(JournalEntry::balanced); }
    }

    public AccountingExportWriter writer(String id) {
        AccountingExportWriter w = writers.get(id == null || id.isBlank() ? QuickBooksOnlineJournalWriter.ID : id.trim().toUpperCase());
        if (w == null) throw new IllegalArgumentException("That export format is not available.");
        return w;
    }

    public List<AccountingExportWriter> writers() { return new ArrayList<>(writers.values()); }

    // ── the account-name mapping ───────────────────────────────────────────

    /** The church's funds and purposes with the account name each exports under. */
    @Transactional(readOnly = true)
    public Map<String, Object> mapping(String appClientId, String target) {
        Names names = names(appClientId, target);
        List<Map<String, Object>> income = new ArrayList<>();
        for (SubSource f : funds.findAllActiveByAppUser(appClientId)) {
            income.add(row(f.getId(), fundLabel(f), names.income.get(f.getId()), defaultIncome(f)));
        }
        List<Map<String, Object>> expense = new ArrayList<>();
        for (Purpose p : purposes.findActiveByAppUser(appClientId)) {
            expense.add(row(p.getId(), p.getPurposeName(), names.expense.get(p.getId()), defaultExpense(p)));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("target", target);
        out.put("bankAccount", names.bank);
        out.put("bankAccountSaved", names.bankSaved);
        out.put("income", income);
        out.put("expense", expense);
        return out;
    }

    private static Map<String, Object> row(Integer id, String label, String saved, String fallback) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("label", label);
        m.put("accountName", saved != null ? saved : fallback);
        m.put("saved", saved != null);
        return m;
    }

    /**
     * Saves the names the church typed. A blank name removes the saved line, so that
     * fund or purpose goes back to exporting under its own name. Ids that are not this
     * church's own funds or purposes are ignored.
     */
    @Transactional
    public void saveMapping(String appClientId, String target, String bankAccount,
                            Map<Integer, String> incomeNames, Map<Integer, String> expenseNames, String actor) {
        Map<String, AccountingExportMap> existing = new HashMap<>();
        for (AccountingExportMap m : maps.findByAppClientIdAndTarget(appClientId, target)) {
            existing.put(m.getKind() + ":" + m.getSourceId(), m);
        }
        put(existing, appClientId, target, AccountingExportMap.KIND_BANK, 0, bankAccount, actor);
        if (incomeNames != null) {
            for (SubSource f : funds.findAllActiveByAppUser(appClientId)) {
                if (incomeNames.containsKey(f.getId())) {
                    put(existing, appClientId, target, AccountingExportMap.KIND_INCOME, f.getId(), incomeNames.get(f.getId()), actor);
                }
            }
        }
        if (expenseNames != null) {
            for (Purpose p : purposes.findActiveByAppUser(appClientId)) {
                if (expenseNames.containsKey(p.getId())) {
                    put(existing, appClientId, target, AccountingExportMap.KIND_EXPENSE, p.getId(), expenseNames.get(p.getId()), actor);
                }
            }
        }
    }

    private void put(Map<String, AccountingExportMap> existing, String appClientId, String target,
                     String kind, Integer sourceId, String rawName, String actor) {
        String name = clean(rawName);
        AccountingExportMap row = existing.get(kind + ":" + sourceId);
        if (name == null) {
            if (row != null) maps.delete(row);
            return;
        }
        if (row == null) {
            row = new AccountingExportMap();
            row.setAppClientId(appClientId);
            row.setTarget(target);
            row.setKind(kind);
            row.setSourceId(sourceId);
        } else if (name.equals(row.getAccountName())) {
            return;
        }
        row.setAccountName(name);
        row.setUpdatedAt(LocalDateTime.now());
        row.setUpdatedBy(actor);
        maps.save(row);
    }

    /** Trimmed, one line, at most 200 characters; null when blank. */
    static String clean(String s) {
        if (s == null) return null;
        String t = s.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim().replaceAll(" {2,}", " ");
        if (t.isEmpty()) return null;
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private static final class Names {
        final Map<Integer, String> income = new HashMap<>();
        final Map<Integer, String> expense = new HashMap<>();
        String bank = DEFAULT_BANK_ACCOUNT;
        boolean bankSaved;
    }

    private Names names(String appClientId, String target) {
        Names n = new Names();
        for (AccountingExportMap m : maps.findByAppClientIdAndTarget(appClientId, target)) {
            if (m.getAccountName() == null || m.getAccountName().isBlank()) continue;
            switch (m.getKind()) {
                case AccountingExportMap.KIND_INCOME -> n.income.put(m.getSourceId(), m.getAccountName());
                case AccountingExportMap.KIND_EXPENSE -> n.expense.put(m.getSourceId(), m.getAccountName());
                case AccountingExportMap.KIND_BANK -> { n.bank = m.getAccountName(); n.bankSaved = true; }
                default -> { }
            }
        }
        return n;
    }

    private static String fundLabel(SubSource f) {
        String main = f.getMainSource() != null ? f.getMainSource().getSourceName() : null;
        return main == null || main.isBlank() || main.equalsIgnoreCase(f.getSourceName())
                ? f.getSourceName() : main + " — " + f.getSourceName();
    }

    private static String defaultIncome(SubSource f) {
        String n = f == null ? null : clean(f.getSourceName());
        return n == null ? "Uncategorized Income" : n;
    }

    private static String defaultExpense(Purpose p) {
        String n = p == null ? null : clean(p.getPurposeName());
        return n == null ? "Uncategorized Expense" : n;
    }

    // ── the export ─────────────────────────────────────────────────────────

    /** Checks the range and returns it; both dates are inclusive. */
    public static LocalDate[] range(String fromIn, String toIn) {
        LocalDate from, to;
        try {
            from = LocalDate.parse(fromIn == null ? "" : fromIn.trim());
            to = LocalDate.parse(toIn == null ? "" : toIn.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Choose a start date and an end date.");
        }
        if (to.isBefore(from)) throw new IllegalArgumentException("The end date cannot be before the start date.");
        if (from.plusDays(MAX_DAYS).isBefore(to) || from.plusDays(MAX_DAYS).isEqual(to)) {
            throw new IllegalArgumentException("Export at most one year at a time.");
        }
        return new LocalDate[]{from, to};
    }

    @Transactional(readOnly = true)
    public Result build(String appClientId, String target, LocalDate from, LocalDate to, Mode mode) {
        if (appClientId == null || appClientId.isBlank()) throw new IllegalArgumentException("Please sign in.");
        Names names = names(appClientId, target);
        List<String> defaulted = new ArrayList<>();
        if (!names.bankSaved) defaulted.add("Bank account → " + names.bank);

        List<Income> in = new ArrayList<>(incomes.findByAppClientIdAndDeleteFlagFalseAndIncomeDateBetween(appClientId, from, to));
        in.sort(Comparator.comparing(Income::getIncomeDate).thenComparing(Income::getId));
        List<Expense> ex = new ArrayList<>(expenses.findByAppClientIdAndDeleteFlagFalseAndExpenseDateBetween(appClientId, from, to));
        ex.sort(Comparator.comparing(Expense::getExpenseDate).thenComparing(Expense::getId));

        BigDecimal incomeTotal = BigDecimal.ZERO, expenseTotal = BigDecimal.ZERO;
        List<JournalEntry> entries = new ArrayList<>();

        // day → (account + method) → net amount
        TreeMap<LocalDate, LinkedHashMap<String, BigDecimal>> incomeByDay = new TreeMap<>();
        TreeMap<LocalDate, LinkedHashMap<String, BigDecimal>> expenseByDay = new TreeMap<>();

        for (Income i : in) {
            BigDecimal amt = amount(i.getAmount());
            incomeTotal = incomeTotal.add(amt);
            if (amt.signum() == 0) continue;
            SubSource f = i.getSubSource();
            String account = f != null && names.income.containsKey(f.getId()) ? names.income.get(f.getId()) : defaultIncome(f);
            if (f == null || !names.income.containsKey(f.getId())) note(defaulted, (f == null ? "No fund" : fundLabel(f)) + " → " + account);
            String method = i.getTransactionType() != null ? i.getTransactionType().getTypeName() : null;
            if (mode == Mode.DETAIL) {
                String who = contributor(i);
                String desc = join(" · ", "Giving", method, blank(i.getRefNo()) ? null : "Ref " + i.getRefNo(), who, i.getNote());
                entries.add(entry("CGP-I-" + i.getId(), i.getIncomeDate(), names.bank, account, amt, desc, true));
            } else {
                incomeByDay.computeIfAbsent(i.getIncomeDate(), d -> new LinkedHashMap<>())
                        .merge(account + "\u0000" + (method == null ? "" : method), amt, BigDecimal::add);
            }
        }
        for (Expense e : ex) {
            BigDecimal amt = amount(e.getAmount());
            expenseTotal = expenseTotal.add(amt);
            if (amt.signum() == 0) continue;
            Purpose p = e.getPurpose();
            String account = p != null && names.expense.containsKey(p.getId()) ? names.expense.get(p.getId()) : defaultExpense(p);
            if (p == null || !names.expense.containsKey(p.getId())) note(defaulted, (p == null ? "No purpose" : p.getPurposeName()) + " → " + account);
            String method = e.getTransactionType() != null ? e.getTransactionType().getTypeName() : null;
            if (mode == Mode.DETAIL) {
                String fund = e.getMainSource() != null ? e.getMainSource().getSourceName() : null;
                String desc = join(" · ", "Expense", method, blank(e.getRefNo()) ? null : "Ref " + e.getRefNo(), fund, e.getNote());
                entries.add(entry("CGP-E-" + e.getId(), e.getExpenseDate(), names.bank, account, amt, desc, false));
            } else {
                expenseByDay.computeIfAbsent(e.getExpenseDate(), d -> new LinkedHashMap<>())
                        .merge(account + "\u0000" + (method == null ? "" : method), amt, BigDecimal::add);
            }
        }
        if (mode != Mode.DETAIL) {
            for (Map.Entry<LocalDate, LinkedHashMap<String, BigDecimal>> d : incomeByDay.entrySet()) {
                JournalEntry j = daily("CGP-I-" + d.getKey().format(COMPACT), d.getKey(), names.bank, d.getValue(), true);
                if (j != null) entries.add(j);
            }
            for (Map.Entry<LocalDate, LinkedHashMap<String, BigDecimal>> d : expenseByDay.entrySet()) {
                JournalEntry j = daily("CGP-E-" + d.getKey().format(COMPACT), d.getKey(), names.bank, d.getValue(), false);
                if (j != null) entries.add(j);
            }
        }
        entries.sort(Comparator.comparing(JournalEntry::date).thenComparing(JournalEntry::number));
        return new Result(entries, incomeTotal, expenseTotal, in.size(), ex.size(), defaulted);
    }

    /** One transaction: the bank on one side, the income or expense account on the other. */
    private static JournalEntry entry(String number, LocalDate date, String bank, String account,
                                      BigDecimal amt, String desc, boolean income) {
        BigDecimal abs = amt.abs();
        // Money in debits the bank; money out credits it. A negative amount reverses the sides.
        boolean bankDebit = income == (amt.signum() > 0);
        List<JournalEntry.Line> lines = new ArrayList<>();
        lines.add(new JournalEntry.Line(bank, bankDebit ? abs : null, bankDebit ? null : abs, desc, null));
        lines.add(new JournalEntry.Line(account, bankDebit ? null : abs, bankDebit ? abs : null, desc, null));
        return new JournalEntry(number, date, lines);
    }

    /** One day's income (or expenses): a line per account and method, and one bank line for the day's net. */
    private static JournalEntry daily(String number, LocalDate date, String bank,
                                      LinkedHashMap<String, BigDecimal> groups, boolean income) {
        List<JournalEntry.Line> lines = new ArrayList<>();
        BigDecimal net = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> g : groups.entrySet()) {
            BigDecimal amt = g.getValue();
            if (amt.signum() == 0) continue;
            net = net.add(amt);
            String[] key = g.getKey().split("\u0000", -1);
            String desc = join(" · ", income ? "Giving" : "Expenses", key[1].isEmpty() ? null : key[1], date.format(US));
            BigDecimal abs = amt.abs();
            boolean credit = income == (amt.signum() > 0);       // income credits its account; an expense debits it
            lines.add(new JournalEntry.Line(key[0], credit ? null : abs, credit ? abs : null, desc, null));
        }
        if (lines.isEmpty()) return null;
        if (net.signum() != 0) {
            BigDecimal abs = net.abs();
            boolean bankDebit = income == (net.signum() > 0);
            String desc = (income ? "Deposits " : "Payments ") + date.format(US);
            lines.add(0, new JournalEntry.Line(bank, bankDebit ? abs : null, bankDebit ? null : abs, desc, null));
        }
        return new JournalEntry(number, date, lines);
    }

    private static BigDecimal amount(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    private static void note(List<String> list, String s) {
        if (!list.contains(s) && list.size() < 200) list.add(s);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static String contributor(Income i) {
        FamilyMember m = i.getMember();
        if (m != null) {
            String n = ((m.getFirstName() == null ? "" : m.getFirstName()) + " " + (m.getLastName() == null ? "" : m.getLastName())).trim();
            if (!n.isEmpty()) return n;
        }
        return blank(i.getGuestName()) ? null : i.getGuestName().trim();
    }

    private static String join(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (blank(p)) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(p.trim());
        }
        return sb.toString();
    }
}
