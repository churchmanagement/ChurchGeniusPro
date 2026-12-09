package com.churchgeniuspro.util;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * Where a church ACCOUNT stands, as sign-in sees it (2026-12-08): the subscription on
 * {@code service_client}, which is separate from a demo/trial login's own access window.
 *
 * <p>Read-only, for the Service Admin screens: a login reset to "ACTIVE, ends in 60 days"
 * still cannot sign in when its church's subscription has ended, and the screens showed only
 * the login's dates. The rule here is the one sign-in applies
 * ({@code LoginRepository.countValid…Login}): not deleted, {@code end_date} AFTER today,
 * status {@code Active}.
 *
 * @param endDate the subscription end date, or null when none is set
 * @param status  the stored status (Active | Hold | Inactive), or null
 * @param deleted the account is soft-deleted
 */
public record AccountStanding(LocalDate endDate, String status, boolean deleted) {

    public static final String ACTIVE = "ACTIVE", EXPIRED = "EXPIRED", INACTIVE = "INACTIVE", DELETED = "DELETED";

    /** ACTIVE | EXPIRED | INACTIVE | DELETED on the given day. The end date itself is already expired. */
    public String state(LocalDate today) {
        if (deleted) return DELETED;
        if (endDate != null && !endDate.isAfter(today)) return EXPIRED;
        if (status != null && !"Active".equals(status)) return INACTIVE;
        return ACTIVE;
    }

    /**
     * What a login can really do: its own status, unless that says it may sign in (ACTIVE or
     * PENDING) while the church account does not allow it — then CHURCH_EXPIRED,
     * CHURCH_INACTIVE or CHURCH_DELETED. An unknown account (null) changes nothing.
     */
    public static String effectiveStatus(String loginStatus, AccountStanding account, LocalDate today) {
        if (account == null || loginStatus == null) return loginStatus;
        if (!"ACTIVE".equals(loginStatus) && !"PENDING".equals(loginStatus)) return loginStatus;
        String s = account.state(today);
        return ACTIVE.equals(s) ? loginStatus : "CHURCH_" + s;
    }

    /** The day access really ends: the earlier of the login's end date and the account's. */
    public static LocalDate effectiveEnd(LocalDate loginEnd, AccountStanding account) {
        LocalDate a = account == null ? null : account.endDate();
        if (loginEnd == null) return a;
        if (a == null) return loginEnd;
        return a.isBefore(loginEnd) ? a : loginEnd;
    }

    /** Every account whose client id starts with one of the prefixes, by client id. */
    public static Map<String, AccountStanding> load(JdbcTemplate jdbc, String... prefixes) {
        Map<String, AccountStanding> out = new HashMap<>();
        if (jdbc == null || prefixes == null || prefixes.length == 0) return out;
        StringBuilder where = new StringBuilder();
        Object[] args = new Object[prefixes.length];
        for (int i = 0; i < prefixes.length; i++) {
            where.append(i == 0 ? "" : " OR ").append("client_id LIKE ?");
            args[i] = prefixes[i] + "%";
        }
        jdbc.query("SELECT client_id, end_date, status, delete_flag FROM service_client WHERE " + where, rs -> {
            java.sql.Date end = rs.getDate("end_date");
            out.put(rs.getString("client_id"), new AccountStanding(end == null ? null : end.toLocalDate(), rs.getString("status"), rs.getBoolean("delete_flag")));
        }, args);
        return out;
    }

    /** Adds {@code accountEndDate}, {@code accountStatus} and {@code accountState} to a row; nulls when the account is unknown. */
    public static void describe(Map<String, Object> row, AccountStanding account, LocalDate today) {
        row.put("accountEndDate", account == null || account.endDate() == null ? null : account.endDate().toString());
        row.put("accountStatus",  account == null ? null : account.status());
        row.put("accountState",   account == null ? null : account.state(today));
    }
}
