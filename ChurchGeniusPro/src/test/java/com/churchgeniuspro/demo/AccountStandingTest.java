package com.churchgeniuspro.demo;

import com.churchgeniuspro.util.AccountStanding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 2026-12-08: Service Admin shows the church account's real end date and whether a login can really sign in. */
@DisplayName("Account standing — the real end date and status behind a demo/trial login")
class AccountStandingTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    @Test
    @DisplayName("same rule as sign-in: the end date itself is already expired; status must be Active; deleted wins")
    void state() {
        assertThat(new AccountStanding(TODAY.plusDays(1), "Active", false).state(TODAY)).isEqualTo("ACTIVE");
        assertThat(new AccountStanding(TODAY, "Active", false).state(TODAY)).isEqualTo("EXPIRED");            // ends today = cannot sign in today
        assertThat(new AccountStanding(TODAY.minusDays(1), "Active", false).state(TODAY)).isEqualTo("EXPIRED");
        assertThat(new AccountStanding(null, "Active", false).state(TODAY)).isEqualTo("ACTIVE");
        assertThat(new AccountStanding(TODAY.plusDays(30), "Hold", false).state(TODAY)).isEqualTo("INACTIVE");
        assertThat(new AccountStanding(TODAY.plusDays(30), "Inactive", false).state(TODAY)).isEqualTo("INACTIVE");
        assertThat(new AccountStanding(TODAY.plusDays(30), "Active", true).state(TODAY)).isEqualTo("DELETED");
        assertThat(new AccountStanding(TODAY.minusDays(1), "Inactive", false).state(TODAY)).isEqualTo("EXPIRED");
    }

    @Test
    @DisplayName("a login reset to ACTIVE under an expired church account reads CHURCH_EXPIRED; its own block or expiry is kept")
    void effectiveStatus() {
        AccountStanding expired = new AccountStanding(TODAY, "Active", false), ok = new AccountStanding(TODAY.plusDays(60), "Active", false);
        assertThat(AccountStanding.effectiveStatus("ACTIVE", expired, TODAY)).isEqualTo("CHURCH_EXPIRED");
        assertThat(AccountStanding.effectiveStatus("PENDING", expired, TODAY)).isEqualTo("CHURCH_EXPIRED");
        assertThat(AccountStanding.effectiveStatus("BLOCKED", expired, TODAY)).isEqualTo("BLOCKED");
        assertThat(AccountStanding.effectiveStatus("EXPIRED", expired, TODAY)).isEqualTo("EXPIRED");
        assertThat(AccountStanding.effectiveStatus("ACTIVE", ok, TODAY)).isEqualTo("ACTIVE");
        assertThat(AccountStanding.effectiveStatus("ACTIVE", new AccountStanding(TODAY.plusDays(9), "Hold", false), TODAY)).isEqualTo("CHURCH_INACTIVE");
        assertThat(AccountStanding.effectiveStatus("ACTIVE", null, TODAY)).isEqualTo("ACTIVE");               // unknown account changes nothing
    }

    @Test
    @DisplayName("the real end date is the earlier of the login's and the church account's")
    void effectiveEnd() {
        LocalDate login = LocalDate.of(2027, 2, 6);
        assertThat(AccountStanding.effectiveEnd(login, new AccountStanding(TODAY, "Active", false))).isEqualTo(TODAY);
        assertThat(AccountStanding.effectiveEnd(login, new AccountStanding(login.plusDays(30), "Active", false))).isEqualTo(login);
        assertThat(AccountStanding.effectiveEnd(login, new AccountStanding(null, "Active", false))).isEqualTo(login);
        assertThat(AccountStanding.effectiveEnd(login, null)).isEqualTo(login);
        assertThat(AccountStanding.effectiveEnd(null, new AccountStanding(TODAY, "Active", false))).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("rows carry the account's end date, stored status and state; an unknown account adds nulls")
    void describe() {
        Map<String, Object> row = new LinkedHashMap<>();
        AccountStanding.describe(row, new AccountStanding(TODAY, "Active", false), TODAY);
        assertThat(row).containsEntry("accountEndDate", "2026-12-08").containsEntry("accountStatus", "Active").containsEntry("accountState", "EXPIRED");
        Map<String, Object> none = new LinkedHashMap<>();
        AccountStanding.describe(none, null, TODAY);
        assertThat(none).containsEntry("accountEndDate", null).containsEntry("accountState", null);
    }

    @Test
    @DisplayName("read-only: the lookup is a SELECT; the Service Admin page shows the account line, real status and real end date")
    void wiring() throws Exception {
        String src = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/util/AccountStanding.java"));
        assertThat(src).contains("SELECT client_id, end_date, status, delete_flag FROM service_client WHERE ")
                .doesNotContain("UPDATE ").doesNotContain("INSERT ").doesNotContain("DELETE ");
        String page = Files.readString(Paths.get("src/main/resources/static/serviceadminhome.html"));
        assertThat(page).contains("+ drAccountLine(first)").contains("td(drRealEnd(r))").contains("td(drRealStatus(r))")
                .contains("A reset alone will NOT let this login sign in").contains("x.accountState");
        assertThat(Files.readString(Paths.get("src/main/java/com/churchgeniuspro/service/DemoAccessService.java")))
                .contains("row.put(\"effectiveStatus\"").contains("row.put(\"effectiveEndDate\"");
    }
}
