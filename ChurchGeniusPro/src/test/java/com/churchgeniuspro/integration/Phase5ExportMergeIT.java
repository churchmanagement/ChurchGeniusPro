package com.churchgeniuspro.integration;

import com.churchgeniuspro.export.AccountingExportService;
import com.churchgeniuspro.export.AccountingExportWriter;
import com.churchgeniuspro.export.JournalEntry;
import com.churchgeniuspro.hibernate.*;
import com.churchgeniuspro.repository.*;
import com.churchgeniuspro.service.MemberMergeService;
import com.churchgeniuspro.service.SetupChecklistService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.PasswordUtil;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 5 on a real PostgreSQL with two churches (2026-12-07): the QuickBooks export's
 * totals against hand-written SQL, the people merge against the real schema (every
 * table in its move list is exercised, so a wrong table or column name fails here),
 * and the phase-3 Getting started counts, which had only been unit-tested.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase5ExportMergeIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 5 — accounting export and people merge on PostgreSQL (two churches)")
class Phase5ExportMergeIT {

    static PostgreSQLContainer<?> POSTGRES;

    static boolean databaseAvailable() {
        if (System.getenv("CGP_IT_JDBC_URL") != null) return true;
        try { return DockerClientFactory.instance().isDockerAvailable(); } catch (Throwable t) { return false; }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        String url = System.getenv("CGP_IT_JDBC_URL");
        if (url != null) {
            r.add("spring.datasource.url", () -> url);
            r.add("spring.datasource.username", () -> System.getenv().getOrDefault("CGP_IT_JDBC_USER", "postgres"));
            r.add("spring.datasource.password", () -> System.getenv().getOrDefault("CGP_IT_JDBC_PASSWORD", ""));
            return;
        }
        POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
        POSTGRES.start();
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static final String A = "CGP-P5-ITA-" + System.currentTimeMillis(), B = A.replace("ITA", "ITB");
    static final LocalDate D1 = LocalDate.of(2026, 11, 1), D2 = LocalDate.of(2026, 11, 2), D3 = LocalDate.of(2026, 11, 30);

    @Autowired AccountingExportService export;
    @Autowired MemberMergeService merge;
    @Autowired SetupChecklistService checklist;
    @Autowired JdbcTemplate jdbc;
    @Autowired FamilyRepository familyRepo; @Autowired FamilyMemberRepository memberRepo;
    @Autowired IncomeRepository incomeRepo; @Autowired ExpenseRepository expenseRepo;
    @Autowired MainSourceRepository mainSourceRepo; @Autowired SubSourceRepository subSourceRepo;
    @Autowired PurposeRepository purposeRepo; @Autowired TransactionTypeRepository typeRepo;
    @Autowired AttendanceRecordRepository attendanceRepo; @Autowired GroupRepository groupRepo; @Autowired GroupMemberRepository groupMemberRepo;
    @Autowired PledgeCampaignRepository campaignRepo; @Autowired PledgeMemberRepository pledgeRepo;
    @Autowired LoginRepository loginRepo; @Autowired MemberMergeLogRepository mergeLogRepo;

    final Map<String, Map<String, Object>> seed = new HashMap<>();

    // ── seed ────────────────────────────────────────────────────────────────

    @BeforeAll
    void seedAll() {
        seedChurch(A, "");
        seedChurch(B, "ZZB ");
    }

    void seedChurch(String cid, String tag) {
        Map<String, Object> m = new HashMap<>(); seed.put(cid, m);
        Family f1 = new Family(); f1.setAppClientId(cid); f1 = familyRepo.save(f1);
        Family f2 = new Family(); f2.setAppClientId(cid); f2 = familyRepo.save(f2);
        FamilyMember head = person(f1, cid, "Mary", "Stone", "mary@x.test", "(913) 555-0100", "Head of Household", 3, 15, 1980);
        FamilyMember dupe = person(f2, cid, " mary ", "STONE", null, "+1 913-555-0100", "Adult", null, null, null);   // same phone, own family
        FamilyMember kid  = person(f1, cid, "Tom", "Stone", null, null, "Son", 6, 1, 2012);
        FamilyMember other = person(f1, cid, "Mary", "Stone-Hill", "mary@x.test", null, "Adult", null, null, null);    // different name
        m.put("f1", f1.getId()); m.put("f2", f2.getId());
        m.put("head", head.getId()); m.put("dupe", dupe.getId()); m.put("kid", kid.getId()); m.put("other", other.getId());

        MainSource ms = new MainSource(); ms.setSourceName(tag + "Offerings"); ms.setAppClientId(cid); ms = mainSourceRepo.save(ms);
        SubSource tithe = fund(ms, cid, tag + "Tithes"), building = fund(ms, cid, tag + "Building, Fund");
        TransactionType check = type(cid, "Check"), cash = type(cid, "Cash");
        Purpose rent = purpose(cid, tag + "Rent"), supplies = purpose(cid, tag + "Supplies");
        m.put("tithe", tithe.getId()); m.put("building", building.getId()); m.put("rent", rent.getId());

        // Income: two days, two funds, two methods, a refund, a deleted row and one outside the range.
        gift(cid, tithe, head, check, D1, "100.00", false, "=SUM(1)");
        gift(cid, tithe, dupe, cash, D1, "40.50", false, null);
        gift(cid, building, dupe, check, D1, "250.00", false, null);
        gift(cid, tithe, head, check, D2, "-25.00", false, "refund");
        gift(cid, tithe, head, check, D2, "75.00", true, "deleted");
        gift(cid, tithe, head, check, D3, "10.00", false, null);
        gift(cid, tithe, head, check, D3.plusDays(1), "999.00", false, "outside");
        spend(cid, rent, ms, check, D1, "800.00", false);
        spend(cid, supplies, ms, cash, D2, "35.25", false);
        spend(cid, supplies, ms, cash, D2, "5.00", true);

        // What the duplicate has that should move — and one of each the kept person already has.
        Group choir = group(cid, tag + "Choir"), ushers = group(cid, tag + "Ushers");
        groupMember(choir, head); groupMember(choir, dupe); groupMember(ushers, dupe);
        attend(cid, head.getId(), D1); attend(cid, dupe.getId(), D1); attend(cid, dupe.getId(), D2);
        PledgeCampaign roof = campaign(cid, tag + "Roof", building.getId()), organ = campaign(cid, tag + "Organ", building.getId());
        pledge(cid, roof, head, f1); pledge(cid, roof, dupe, f2); pledge(cid, organ, dupe, f2);
        m.put("choir", choir.getId()); m.put("ushers", ushers.getId()); m.put("organ", organ.getId());
    }

    FamilyMember person(Family f, String cid, String first, String last, String email, String phone, String role, Integer mo, Integer d, Integer y) {
        FamilyMember m = new FamilyMember(); m.setFamily(f); m.setAppClientId(cid); m.setFirstName(first); m.setLastName(last);
        m.setEmail(email); m.setPhone(phone); m.setRole(role); m.setBirthdayMonth(mo); m.setBirthdayDay(d); m.setBirthdayYear(y);
        return memberRepo.save(m);
    }
    SubSource fund(MainSource ms, String cid, String name) { SubSource s = new SubSource(); s.setSourceName(name); s.setMainSource(ms); s.setAppClientId(cid); return subSourceRepo.save(s); }
    TransactionType type(String cid, String name) { TransactionType t = new TransactionType(); t.setTypeName(name); t.setAppClientId(cid); return typeRepo.save(t); }
    Purpose purpose(String cid, String name) { Purpose p = new Purpose(); p.setPurposeName(name); p.setAppClientId(cid); return purposeRepo.save(p); }
    void gift(String cid, SubSource ss, FamilyMember m, TransactionType t, LocalDate d, String amount, boolean deleted, String note) {
        Income i = new Income(); i.setAppClientId(cid); i.setSubSource(ss); i.setMember(m); i.setTransactionType(t); i.setIncomeDate(d);
        i.setAmount(new BigDecimal(amount)); i.setNote(note); i = incomeRepo.save(i);
        if (deleted) { i.setDeleteFlag(true); incomeRepo.save(i); }
    }
    void spend(String cid, Purpose p, MainSource ms, TransactionType t, LocalDate d, String amount, boolean deleted) {
        Expense e = new Expense(); e.setAppClientId(cid); e.setPurpose(p); e.setMainSource(ms); e.setTransactionType(t); e.setExpenseDate(d);
        e.setAmount(new BigDecimal(amount)); e = expenseRepo.save(e);
        if (deleted) { e.setDeleteFlag(true); expenseRepo.save(e); }
    }
    Group group(String cid, String name) { Group g = new Group(); g.setAppClientId(cid); g.setGroupName(name); return groupRepo.save(g); }
    void groupMember(Group g, FamilyMember m) {
        GroupMember gm = new GroupMember(); gm.setGroup(g); gm.setAppClientId(g.getAppClientId()); gm.setFirstName("Mary"); gm.setLastName("Stone");
        gm.setFamilyMemberId(m.getId()); groupMemberRepo.save(gm);
    }
    void attend(String cid, Integer memberId, LocalDate d) {
        AttendanceRecord a = new AttendanceRecord(); a.setClientId(cid); a.setFamilyMemberId(memberId); a.setPersonType("MEMBER");
        a.setAttendanceDate(d); a.setStatus("PRESENT"); a.setServiceType("Sunday"); attendanceRepo.save(a);
    }
    PledgeCampaign campaign(String cid, String name, Integer fundId) {
        PledgeCampaign pc = new PledgeCampaign(); pc.setClientId(cid); pc.setName(name); pc.setSubSourceId(fundId); pc.setStatus("ACTIVE"); return campaignRepo.save(pc);
    }
    void pledge(String cid, PledgeCampaign c, FamilyMember m, Family f) {
        PledgeMember pm = new PledgeMember(); pm.setClientId(cid); pm.setCampaignId(c.getId()); pm.setFamilyMemberId(m.getId()); pm.setFamilyId(f.getId());
        pm.setPledgeAmount(new BigDecimal("500")); pledgeRepo.save(pm);
    }

    int id(String cid, String key) { return (Integer) seed.get(cid).get(key); }
    BigDecimal sql(String q, Object... args) { return jdbc.queryForObject(q, BigDecimal.class, args); }
    long n(String q, Object... args) { return jdbc.queryForObject(q, Long.class, args); }

    // ── accounting export ───────────────────────────────────────────────────

    @Test @Order(1) @DisplayName("export totals equal hand SQL for the range; deleted and out-of-range rows are excluded; every journal balances")
    void exportTotals() {
        for (AccountingExportService.Mode mode : AccountingExportService.Mode.values()) {
            AccountingExportService.Result r = export.build(A, "QBO", D1, D3, mode);
            BigDecimal income = sql("SELECT COALESCE(SUM(amount),0) FROM income WHERE app_client_id = ? AND delete_flag = false AND income_date BETWEEN ? AND ?", A, D1, D3);
            BigDecimal expense = sql("SELECT COALESCE(SUM(amount),0) FROM expense WHERE app_client_id = ? AND delete_flag = false AND expense_date BETWEEN ? AND ?", A, D1, D3);
            assertThat(r.incomeTotal()).as(mode + " income").isEqualByComparingTo(income).isEqualByComparingTo("375.50");
            assertThat(r.expenseTotal()).as(mode + " expense").isEqualByComparingTo(expense).isEqualByComparingTo("835.25");
            assertThat(r.incomeCount()).isEqualTo(5);
            assertThat(r.expenseCount()).isEqualTo(2);
            assertThat(r.balanced()).isTrue();
            for (JournalEntry j : r.entries()) assertThat(j.totalDebits()).as(j.number()).isEqualByComparingTo(j.totalCredits());

            // Net effect on the bank account = income − expenses; on the income and expense accounts = their totals.
            BigDecimal bank = BigDecimal.ZERO, incomeAcc = BigDecimal.ZERO, expenseAcc = BigDecimal.ZERO;
            for (JournalEntry j : r.entries()) for (JournalEntry.Line l : j.lines()) {
                BigDecimal dr = l.debit() == null ? BigDecimal.ZERO : l.debit(), cr = l.credit() == null ? BigDecimal.ZERO : l.credit();
                if (l.account().equals("Checking")) bank = bank.add(dr).subtract(cr);
                else if (j.number().startsWith("CGP-I-")) incomeAcc = incomeAcc.add(cr).subtract(dr);
                else expenseAcc = expenseAcc.add(dr).subtract(cr);
                assertThat(dr.signum() == 0 ^ cr.signum() == 0).as("one side per line").isTrue();
                assertThat(l.account()).doesNotContain("ZZB");
            }
            assertThat(incomeAcc).as(mode + " income accounts").isEqualByComparingTo(income);
            assertThat(expenseAcc).as(mode + " expense accounts").isEqualByComparingTo(expense);
            assertThat(bank).as(mode + " bank").isEqualByComparingTo(income.subtract(expense));
        }
        // A single day is inclusive at both ends; an empty range gives nothing.
        assertThat(export.build(A, "QBO", D3, D3, AccountingExportService.Mode.DAILY).incomeTotal()).isEqualByComparingTo("10.00");
        assertThat(export.build(A, "QBO", D3.plusDays(5), D3.plusDays(6), AccountingExportService.Mode.DAILY).entries()).isEmpty();
    }

    @Test @Order(2) @DisplayName("daily mode totals per account and method with no names; detail mode has one journal per transaction; the CSV is well-formed")
    void exportShapes() {
        AccountingExportService.Result daily = export.build(A, "QBO", D1, D3, AccountingExportService.Mode.DAILY);
        assertThat(daily.entries()).extracting(JournalEntry::number)
                .containsExactly("CGP-E-20261101", "CGP-I-20261101", "CGP-E-20261102", "CGP-I-20261102", "CGP-I-20261130");
        JournalEntry d1 = daily.entries().get(1);
        assertThat(d1.lines()).hasSize(4);                                   // bank + Tithes/Check + Tithes/Cash + Building/Check
        assertThat(d1.lines().get(0).debit()).isEqualByComparingTo("390.50");
        JournalEntry refundDay = daily.entries().get(3);                     // net −25: the bank is credited, the income account debited
        assertThat(refundDay.lines().get(0).credit()).isEqualByComparingTo("25.00");
        assertThat(refundDay.lines().get(1).debit()).isEqualByComparingTo("25.00");

        AccountingExportWriter w = export.writer("QBO");
        String csv = new String(w.write(daily.entries(), "x").get(0).content(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("Journal No,Journal Date,Account Name,Debits,Credits,Description,Name\r\n");
        assertThat(csv).contains("CGP-I-20261101,11/01/2026,Checking,390.50,,").contains("\"Building, Fund\"");
        assertThat(csv).doesNotContain("Mary", "Stone", "SUM(");              // no contributor names or notes in daily mode

        AccountingExportService.Result detail = export.build(A, "QBO", D1, D3, AccountingExportService.Mode.DETAIL);
        assertThat(detail.entries()).hasSize(7);
        String dcsv = new String(w.write(detail.entries(), "x").get(0).content(), StandardCharsets.UTF_8);
        assertThat(dcsv).contains("Mary Stone").doesNotContain(",=SUM(1)");    // a typed formula cannot start a cell

        // The church's own account names are used once saved, and only its own ids are accepted.
        export.saveMapping(A, "QBO", "Operating Account", Map.of(id(A, "tithe"), "Income:Tithes", id(B, "tithe"), "HACK"), Map.of(id(A, "rent"), "Facilities:Rent"), "it");
        AccountingExportService.Result mapped = export.build(A, "QBO", D1, D1, AccountingExportService.Mode.DAILY);
        assertThat(mapped.entries().stream().flatMap(j -> j.lines().stream()).map(JournalEntry.Line::account))
                .contains("Operating Account", "Income:Tithes", "Facilities:Rent").doesNotContain("Checking", "HACK");
        assertThat(n("SELECT COUNT(*) FROM accounting_export_map WHERE app_client_id = ?", A)).isEqualTo(3);
        assertThat(n("SELECT COUNT(*) FROM accounting_export_map WHERE account_name = 'HACK'")).isZero();
        assertThat(export.build(B, "QBO", D1, D1, AccountingExportService.Mode.DAILY).entries().stream()
                .flatMap(j -> j.lines().stream()).map(JournalEntry.Line::account)).contains("Checking").doesNotContain("Operating Account");
        // Blank removes the saved name again.
        Map<Integer, String> blank = new HashMap<>(); blank.put(id(A, "tithe"), " ");
        export.saveMapping(A, "QBO", "Operating Account", blank, null, "it");
        assertThat(n("SELECT COUNT(*) FROM accounting_export_map WHERE app_client_id = ? AND kind = 'INCOME'", A)).isZero();
    }

    // ── getting started (phase 3) ───────────────────────────────────────────

    @Test @Order(3) @DisplayName("the Getting started counts run on PostgreSQL and see only their own church")
    void checklistCounts() {
        Map<String, Boolean> done = new HashMap<>();
        for (SetupChecklistService.Step s : checklist.steps(A)) done.put(s.key(), s.done());
        assertThat(done).containsEntry("people", true).containsEntry("income", true).containsEntry("team", false).containsEntry("event", false);
        for (SetupChecklistService.Step s : checklist.steps("CGP-NOBODY")) assertThat(s.done()).isFalse();
    }

    // ── duplicates and merge ────────────────────────────────────────────────

    @Test @Order(4) @DisplayName("duplicates: same name plus a shared phone is found; a different surname or another church is not")
    @SuppressWarnings("unchecked")
    void findsDuplicates() {
        List<Map<String, Object>> pairs = merge.possibleDuplicates(A);
        assertThat(pairs).hasSize(1);
        Set<Object> ids = Set.of(((Map<String, Object>) pairs.get(0).get("a")).get("id"), ((Map<String, Object>) pairs.get(0).get("b")).get("id"));
        assertThat(ids).containsExactlyInAnyOrder(id(A, "head"), id(A, "dupe"));
        assertThat((List<String>) pairs.get(0).get("matchedOn")).containsExactly("phone");
    }

    @Test @Order(5) @DisplayName("merge is refused across churches, for the same person, for a family head with others, and for a portal login")
    void mergeRefusals() {
        assertThatThrownBy(() -> merge.merge(A, id(A, "head"), id(B, "dupe"), "it")).hasMessageContaining("not found");
        assertThatThrownBy(() -> merge.merge(A, id(B, "head"), id(B, "dupe"), "it")).hasMessageContaining("not found");
        assertThatThrownBy(() -> merge.merge(A, id(A, "head"), id(A, "head"), "it")).hasMessageContaining("two different people");
        assertThatThrownBy(() -> merge.merge(A, id(A, "dupe"), id(A, "head"), "it")).hasMessageContaining("head of a family");
        assertThatThrownBy(() -> merge.merge(null, id(A, "head"), id(A, "dupe"), "it")).hasMessageContaining("sign in");

        // Give the duplicate a Member Portal login: it can no longer be the one removed.
        FamilyMember dupe = memberRepo.findById(id(A, "dupe")).orElseThrow();
        dupe.setMemberRef("MBR-p5-" + System.nanoTime()); memberRepo.save(dupe);
        SignUp s = new SignUp(); s.setUsername("p5." + System.nanoTime()); s.setPassword(PasswordUtil.encode("x")); s.setClientId(dupe.getMemberRef());
        s.setChurch(false); s.setActive(true); s.setDeleted(false); s = loginRepo.save(s);
        assertThatThrownBy(() -> merge.merge(A, id(A, "head"), id(A, "dupe"), "it")).hasMessageContaining("Member Portal login");
        loginRepo.delete(s);
        dupe.setMemberRef(null); memberRepo.save(dupe);

        assertThat(n("SELECT COUNT(*) FROM member_merge_log WHERE app_client_id IN (?, ?)", A, B)).isZero();
        assertThat(n("SELECT COUNT(*) FROM family_member WHERE delete_flag = true AND app_client_id IN (?, ?)", A, B)).isZero();
    }

    @Test @Order(6) @DisplayName("merge moves the history, never doubles what the kept person already has, soft-deletes, logs, and leaves the other church alone")
    @SuppressWarnings("unchecked")
    void mergeMoves() {
        int keep = id(A, "head"), gone = id(A, "dupe");
        BigDecimal churchGiving = sql("SELECT SUM(amount) FROM income WHERE app_client_id = ? AND delete_flag = false", A);
        BigDecimal pairGiving = sql("SELECT SUM(amount) FROM income WHERE app_client_id = ? AND delete_flag = false AND member_id IN (?, ?)", A, keep, gone);
        long bRows = n("SELECT COUNT(*) FROM income WHERE app_client_id = ? AND member_id = ?", B, id(B, "dupe"));

        Map<String, Object> preview = merge.preview(A, keep, gone);
        assertThat((List<String>) preview.get("fills")).isEmpty();              // the head already has every detail the duplicate has
        assertThat(preview.get("familyRemoved")).isEqualTo(true);
        assertThat(n("SELECT COUNT(*) FROM family_member WHERE id = ? AND delete_flag = true", gone)).isZero();   // preview changed nothing

        Map<String, Object> out = merge.merge(A, keep, gone, "it.admin");
        Map<String, Long> moved = (Map<String, Long>) out.get("moved");
        assertThat(moved).containsEntry("income.member_id", 2L)
                .containsEntry("group_member.family_member_id", 1L)             // Ushers; Choir already had the head
                .containsEntry("attendance_record.family_member_id", 1L)        // D2; D1 already had the head
                .containsEntry("pledge_member.family_member_id", 1L);           // Organ; Roof already had the head

        // Giving: nothing lost, nothing counted twice.
        assertThat(sql("SELECT SUM(amount) FROM income WHERE app_client_id = ? AND delete_flag = false", A)).isEqualByComparingTo(churchGiving);
        assertThat(sql("SELECT SUM(amount) FROM income WHERE app_client_id = ? AND delete_flag = false AND member_id = ?", A, keep)).isEqualByComparingTo(pairGiving);
        assertThat(n("SELECT COUNT(*) FROM income WHERE member_id = ?", gone)).isZero();
        // No doubles for the kept person.
        assertThat(n("SELECT COUNT(*) FROM group_member WHERE family_member_id = ? AND group_id = ? AND delete_flag = false", keep, id(A, "choir"))).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM group_member WHERE family_member_id = ? AND group_id = ?", keep, id(A, "ushers"))).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM attendance_record WHERE family_member_id = ? AND attendance_date = ? AND delete_flag = false", keep, D1)).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM attendance_record WHERE family_member_id = ? AND attendance_date = ?", keep, D2)).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM pledge_member WHERE family_member_id = ? AND campaign_id = ?", keep, id(A, "organ"))).isEqualTo(1);
        // What stayed is still on the removed record — nothing was erased.
        assertThat(n("SELECT COUNT(*) FROM group_member WHERE family_member_id = ?", gone)).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM family_member WHERE id = ? AND delete_flag = true", gone)).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM family WHERE id = ? AND delete_flag = true", id(A, "f2"))).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM family WHERE id = ? AND delete_flag = false", id(A, "f1"))).isEqualTo(1);
        assertThat(n("SELECT COUNT(*) FROM family_member WHERE id IN (?, ?) AND delete_flag = false", keep, id(A, "kid"))).isEqualTo(2);
        // The log.
        MemberMergeLog log = mergeLogRepo.findTop50ByAppClientIdOrderByMergedAtDesc(A).get(0);
        assertThat(log.getKeptMemberId()).isEqualTo(keep);
        assertThat(log.getRemovedMemberId()).isEqualTo(gone);
        assertThat(log.getMergedBy()).isEqualTo("it.admin");
        assertThat(log.getMovedJson()).contains("income.member_id");
        assertThat(log.isFamilyRemoved()).isTrue();
        // The other church: untouched.
        assertThat(n("SELECT COUNT(*) FROM income WHERE app_client_id = ? AND member_id = ?", B, id(B, "dupe"))).isEqualTo(bRows);
        assertThat(n("SELECT COUNT(*) FROM family_member WHERE delete_flag = true AND app_client_id = ?", B)).isZero();
        assertThat(mergeLogRepo.findTop50ByAppClientIdOrderByMergedAtDesc(B)).isEmpty();
        // Gone from the duplicates list; cannot be merged again.
        assertThat(merge.possibleDuplicates(A)).isEmpty();
        assertThatThrownBy(() -> merge.merge(A, keep, gone, "it")).hasMessageContaining("not found");
    }

    @Test @Order(7) @DisplayName("merge fills only the kept person's blank details")
    void mergeFillsBlanks() {
        // In church B keep the sparse duplicate's... reverse case: keep the head, but blank its email first.
        FamilyMember head = memberRepo.findById(id(B, "head")).orElseThrow();
        FamilyMember dupe = memberRepo.findById(id(B, "dupe")).orElseThrow();
        head.setEmail(null); memberRepo.save(head);
        dupe.setEmail("mary.b@x.test"); dupe.setCity("Olathe"); dupe.setPhone("000-000-0000"); memberRepo.save(dupe);
        Map<String, Object> out = merge.merge(B, head.getId(), dupe.getId(), "it");
        assertThat((List<?>) out.get("filled")).asList().contains("email", "address");
        FamilyMember after = memberRepo.findById(head.getId()).orElseThrow();
        assertThat(after.getEmail()).isEqualTo("mary.b@x.test");
        assertThat(after.getCity()).isEqualTo("Olathe");
        assertThat(after.getPhone()).isEqualTo("(913) 555-0100");            // the kept person's own value wins
    }
}
