package com.churchgeniuspro.plaid.service;

import com.churchgeniuspro.hibernate.Expense;
import com.churchgeniuspro.hibernate.Income;
import com.churchgeniuspro.hibernate.TransactionType;
import com.churchgeniuspro.plaid.entity.PlaidTransactionStaging;
import com.churchgeniuspro.plaid.repository.PlaidTransactionStagingRepository;
import com.churchgeniuspro.repository.TransactionTypeRepository;
import com.churchgeniuspro.service.ExpenseService;
import com.churchgeniuspro.service.IncomeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Bank Sync learned suggestions and one-tap approval (phase 6, 2026-12-07): a
 * suggestion comes only from this church's own agreeing approvals of the same
 * merchant, is recomputed on the server when applied, and goes through the ordinary
 * approval with all of its safeguards.
 */
@DisplayName("Bank Sync — learned suggestions and one-tap approval")
class PlaidSuggestionPhase6Test {

    private static final String CHURCH = "CHR-ours", OTHER = "CHR-theirs";

    PlaidTransactionStagingRepository stagingRepo;
    IncomeService incomeService;
    ExpenseService expenseService;
    TransactionTypeRepository typeRepo;
    PlaidAuditService audit;
    PlaidReviewService review;
    final List<PlaidTransactionStaging> ours = new ArrayList<>(), theirs = new ArrayList<>();
    int nextId = 1;

    @BeforeEach
    void setUp() {
        stagingRepo = mock(PlaidTransactionStagingRepository.class);
        incomeService = mock(IncomeService.class);
        expenseService = mock(ExpenseService.class);
        typeRepo = mock(TransactionTypeRepository.class);
        audit = mock(PlaidAuditService.class);
        review = new PlaidReviewService(stagingRepo, incomeService, expenseService, typeRepo, audit);

        when(stagingRepo.findByClientIdAndStatusOrderByTxnDateDesc(anyString(), anyString())).thenAnswer(i -> {
            List<PlaidTransactionStaging> src = CHURCH.equals(i.getArgument(0)) ? ours : OTHER.equals(i.getArgument(0)) ? theirs : List.of();
            List<PlaidTransactionStaging> out = new ArrayList<>(src.stream().filter(r -> r.getStatus().equals(i.getArgument(1))).toList());
            out.sort((a, b) -> b.getTxnDate().compareTo(a.getTxnDate()));
            return out;
        });
        when(stagingRepo.findByIdAndClientId(anyInt(), anyString())).thenAnswer(i ->
                (CHURCH.equals(i.getArgument(1)) ? ours : theirs).stream().filter(r -> r.getId().equals(i.getArgument(0))).findFirst());
        when(stagingRepo.claimPending(anyInt(), anyString(), anyString(), anyString(), any())).thenReturn(1);
        when(stagingRepo.save(any(PlaidTransactionStaging.class))).thenAnswer(i -> i.getArgument(0));

        when(incomeService.getAllSubSources(CHURCH)).thenReturn(List.of(Map.of("id", 10, "sourceName", "Tithes"), Map.of("id", 11, "sourceName", "Building")));
        when(expenseService.getAllPurposes(CHURCH)).thenReturn(List.of(Map.of("id", 20, "purposeName", "Utilities"), Map.of("id", 21, "purposeName", "Supplies")));
        when(expenseService.getAllFunds(CHURCH)).thenReturn(List.of(Map.of("id", 30, "sourceName", "General")));
        TransactionType ach = new TransactionType(); ach.setId(40); ach.setTypeName("ACH");
        TransactionType card = new TransactionType(); card.setId(41); card.setTypeName("Card");
        when(typeRepo.findActiveByAppUser(CHURCH)).thenReturn(List.of(ach, card));

        Income in = new Income(); in.setId(900);
        when(incomeService.createIncome(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(in);
        Expense ex = new Expense(); ex.setId(901);
        when(expenseService.createExpense(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(ex);
    }

    private PlaidTransactionStaging row(List<PlaidTransactionStaging> into, String client, String status, String direction, String merchant, int daysAgo) {
        PlaidTransactionStaging r = new PlaidTransactionStaging();
        r.setId(nextId++);
        r.setClientId(client);
        r.setPlaidTransactionId("plaid-" + r.getId());
        r.setDirection(direction);
        r.setAmount(new BigDecimal("120.00"));
        r.setTxnDate(LocalDate.of(2026, 12, 1).minusDays(daysAgo));
        r.setMerchantName(merchant);
        r.setName(merchant);
        r.setStatus(status);
        r.setPending(false);
        r.setRemoved(false);
        into.add(r);
        return r;
    }

    private PlaidTransactionStaging approvedExpense(String merchant, int daysAgo, int purpose, int method) {
        PlaidTransactionStaging r = row(ours, CHURCH, "APPROVED", "EXPENSE", merchant, daysAgo);
        r.setMappedPurposeId(purpose); r.setMappedMainSourceId(30); r.setMappedTransactionTypeId(method); r.setPromotedExpenseId(500 + r.getId());
        return r;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> suggestionFor(PlaidTransactionStaging r) {
        Map<String, Object> row = review.list(CHURCH, "PENDING", null).stream().filter(m -> m.get("id").equals(r.getId())).findFirst().orElseThrow();
        return (Map<String, Object>) row.get("suggestion");
    }

    @Test @DisplayName("two agreeing approvals of the same merchant give a suggestion; the merchant is matched ignoring case, digits and punctuation")
    void suggests() {
        approvedExpense("Evergy #4471", 30, 20, 40);
        approvedExpense("EVERGY", 60, 20, 40);
        PlaidTransactionStaging pending = row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy  0093", 1);
        Map<String, Object> s = suggestionFor(pending);
        assertThat(s).containsEntry("mappedPurposeId", 20).containsEntry("mappedMainSourceId", 30).containsEntry("mappedTransactionTypeId", 40)
                .containsEntry("agree", 2).containsEntry("lookedAt", 2);
    }

    @Test @DisplayName("no suggestion from one approval, from history that disagrees, for another direction, or for another merchant")
    void noGuessing() {
        approvedExpense("Staples", 10, 21, 41);
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Staples", 1))).isNull();          // only one
        approvedExpense("Amazon", 10, 21, 41); approvedExpense("Amazon", 20, 20, 41);
        approvedExpense("Amazon", 30, 21, 41); approvedExpense("Amazon", 40, 20, 41);
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Amazon", 1))).isNull();           // two each: a tie
        approvedExpense("Evergy", 10, 20, 40); approvedExpense("Evergy", 20, 20, 40);
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "INCOME", "Evergy", 1))).isNull();            // expense history, income row
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Evergreen Lawn", 1))).isNull();   // a different merchant
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "AB", 1))).isNull();               // too little to match on
    }

    @Test @DisplayName("only the last five approvals count, a clear majority wins, and a deleted fund or method gives no suggestion")
    void recentMajorityAndLiveLookups() {
        for (int d : new int[]{5, 10, 15}) approvedExpense("Costco", d, 21, 41);     // recent: Supplies
        approvedExpense("Costco", 20, 20, 41);                                       // one older exception
        approvedExpense("Costco", 25, 21, 41);
        for (int d : new int[]{200, 210, 220, 230}) approvedExpense("Costco", d, 20, 40);   // older habit, outside the last five
        Map<String, Object> s = suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Costco", 1));
        assertThat(s).containsEntry("mappedPurposeId", 21).containsEntry("agree", 4).containsEntry("lookedAt", 5);

        // The purpose the history points at no longer exists for this church.
        when(expenseService.getAllPurposes(CHURCH)).thenReturn(List.of(Map.of("id", 20, "purposeName", "Utilities")));
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Costco", 1))).isNull();
    }

    @Test @DisplayName("another church's approvals never produce a suggestion here")
    void tenantIsolation() {
        for (int d : new int[]{5, 10, 15}) {
            PlaidTransactionStaging r = row(theirs, OTHER, "APPROVED", "EXPENSE", "Evergy", d);
            r.setMappedPurposeId(20); r.setMappedMainSourceId(30); r.setMappedTransactionTypeId(40); r.setPromotedExpenseId(1);
        }
        assertThat(suggestionFor(row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy", 1))).isNull();
    }

    @Test @DisplayName("no suggestion for a row still pending at the bank, a refund, or a row the reviewer already mapped")
    void whenNotOffered() {
        approvedExpense("Evergy", 10, 20, 40); approvedExpense("Evergy", 20, 20, 40);
        PlaidTransactionStaging atBank = row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy", 1); atBank.setPending(true);
        PlaidTransactionStaging refund = row(ours, CHURCH, "PENDING", "REFUND", "Evergy", 1);
        PlaidTransactionStaging mapped = row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy", 1);
        mapped.setMappedPurposeId(21); mapped.setMappedMainSourceId(30); mapped.setMappedTransactionTypeId(41);
        assertThat(suggestionFor(atBank)).isNull();
        assertThat(suggestionFor(refund)).isNull();
        assertThat(suggestionFor(mapped)).isNull();
    }

    @Test @DisplayName("one tap: the server's own suggestion is applied, then the ordinary approval posts it with importRef and no forced duplicate override")
    void approveSuggested() {
        approvedExpense("Evergy", 10, 20, 40); approvedExpense("Evergy", 20, 20, 40);
        PlaidTransactionStaging pending = row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy", 1);
        pending.setMappedTransactionTypeId(41);                       // the reviewer already chose Card: kept

        Map<String, Object> out = review.approveSuggested(CHURCH, pending.getId(), "pat", false);
        assertThat(out).containsEntry("status", "APPROVED").containsEntry("mappedPurposeId", 20).containsEntry("mappedTransactionTypeId", 41);
        verify(expenseService).createExpense(eq(20), eq(30), eq(pending.getTxnDate()), eq(41), isNull(), eq(new BigDecimal("120.00")),
                any(), eq(false), eq(CHURCH), eq("pat"), eq("plaid:plaid-" + pending.getId()), eq(false));
        verify(stagingRepo).claimPending(eq(pending.getId()), eq(CHURCH), eq("APPROVED"), eq("pat"), any());
        verify(audit).record(eq(CHURCH), eq("pat"), eq("TXN_SUGGESTION_APPLIED"), anyString(), anyString());
    }

    @Test @DisplayName("one tap is refused when there is nothing to suggest, for another church's row, and for a row pending at the bank — nothing is posted")
    void approveSuggestedRefusals() {
        PlaidTransactionStaging lonely = row(ours, CHURCH, "PENDING", "EXPENSE", "New Vendor", 1);
        assertThatThrownBy(() -> review.approveSuggested(CHURCH, lonely.getId(), "pat", false)).hasMessageContaining("no suggestion");

        approvedExpense("Evergy", 10, 20, 40); approvedExpense("Evergy", 20, 20, 40);
        PlaidTransactionStaging other = row(theirs, OTHER, "PENDING", "EXPENSE", "Evergy", 1);
        assertThatThrownBy(() -> review.approveSuggested(CHURCH, other.getId(), "pat", false)).hasMessageContaining("not found");

        PlaidTransactionStaging atBank = row(ours, CHURCH, "PENDING", "EXPENSE", "Evergy", 1); atBank.setPending(true);
        assertThatThrownBy(() -> review.approveSuggested(CHURCH, atBank.getId(), "pat", false)).isInstanceOf(IllegalArgumentException.class);

        verify(expenseService, never()).createExpense(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyString(), anyString(), anyString(), anyBoolean());
        verify(stagingRepo, never()).claimPending(anyInt(), anyString(), anyString(), anyString(), any());
    }

    @Test @DisplayName("the review page shows the suggestion and sends no mapping with the one-tap request")
    void page() throws Exception {
        String html = Files.readString(Paths.get("src/main/resources/static/plaidReview.html"));
        assertThat(html).contains("Approve as suggested", "/approve-suggested", "matches '+Number(t.suggestion.agree)");
        String fn = html.substring(html.indexOf("async function approveSuggested"), html.indexOf("function renderRow"));
        assertThat(fn).doesNotContain("mappedPurposeId", "mappedSubSourceId", "mappedTransactionTypeId");
    }

    @Test @DisplayName("kids: the kiosk label carries an allergy mark without details; staff check-in shows and prints the details after an acknowledgement")
    void kidsAllergy() throws Exception {
        String kiosk = Files.readString(Paths.get("src/main/resources/static/kidsCheckin.html"));
        assertThat(kiosk).contains("ALLERGY &mdash; ASK STAFF", "_allergyKids[String(c.id)] = !!c.hasAllergy");
        assertThat(kiosk).doesNotContain("c.allergies", "data.child.allergies");
        String pub = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/PublicKidsCheckinController.java"));
        assertThat(pub).contains("row.put(\"hasAllergy\"").doesNotContain("put(\"allergies\"");

        String staff = Files.readString(Paths.get("src/main/resources/static/kidsMinistry.html"));
        assertThat(staff).contains("id=\"successAllergy\"", "I have seen this", "function kmAckAllergy", "kmShowAllergyAlert(childId)");
        String print = staff.substring(staff.indexOf("function printSecurityCode"), staff.indexOf("function lookupByPhone"));
        assertThat(print).contains("kmAllergyFor(childId)", "pe(allergy)", "childName = pe(childName)");
    }
}
