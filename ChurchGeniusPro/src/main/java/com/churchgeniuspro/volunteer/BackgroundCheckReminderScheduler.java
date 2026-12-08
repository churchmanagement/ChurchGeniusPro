package com.churchgeniuspro.volunteer;

import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.EmailMask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tells a church's admins when a volunteer's background check is about to expire (2026-12-08).
 *
 * <p>Daily at 7:15 a.m. Central. For each church with a cleared check expiring within
 * {@link BackgroundCheckService#EXPIRING_DAYS} days that has not been announced yet, one email
 * goes to the church's enabled Admin and SuperAdmin logins, listing the people and the dates —
 * nothing about the outcome of any check. A check is announced once per expiry date
 * ({@code reminder_sent_log}, type {@code BG_CHECK_EXPIRY}); the claim is released if nothing
 * could be sent. Skipped for a church whose account is not active or whose plan has no
 * Volunteer Scheduling.
 */
@Service
public class BackgroundCheckReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(BackgroundCheckReminderScheduler.class);
    public static final String TYPE = "BG_CHECK_EXPIRY";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    static final String CHURCHES = "SELECT DISTINCT app_client_id FROM volunteer_background_check WHERE status = 'CLEARED' "
            + "AND expiry_date IS NOT NULL AND expiry_date >= :today AND expiry_date <= :until ORDER BY app_client_id";

    static final String ADMINS = "SELECT email FROM app_user WHERE client_id = :cid AND delete_flag = false AND enabled = true "
            + "AND role IN ('Admin', 'SuperAdmin') AND email IS NOT NULL AND TRIM(email) <> '' ORDER BY id";

    /** Any day, not just today: a check is announced once per expiry date. */
    static final String ANNOUNCED = "SELECT COUNT(*) FROM reminder_sent_log WHERE app_client_id = :cid AND reminder_type = :type AND reference_key = :key";

    private final NamedParameterJdbcTemplate jdbc;
    private final BackgroundCheckService service;
    private final ReminderSentLogRepository sentLog;
    private final EmailService email;
    private final SubscriptionService subscriptions;

    @Value("${volunteers.background-check.reminder.enabled:true}")
    boolean enabled = true;

    @Value("${app.base-url:}")
    String baseUrl = "";

    public BackgroundCheckReminderScheduler(NamedParameterJdbcTemplate jdbc, BackgroundCheckService service, ReminderSentLogRepository sentLog,
                                            EmailService email, SubscriptionService subscriptions) {
        this.jdbc = jdbc;
        this.service = service;
        this.sentLog = sentLog;
        this.email = email;
        this.subscriptions = subscriptions;
    }

    @Scheduled(cron = "${scheduler.job.background-check-reminder:0 15 7 * * *}", zone = "America/Chicago")
    public void run() {
        if (!enabled) return;
        try { runFor(AppClock.today()); } catch (Exception e) {
            log.warn("Background-check reminder failed ({})", e.getClass().getSimpleName());
        }
    }

    /** @return the number of churches that were emailed. */
    public int runFor(LocalDate today) {
        List<String> churches = jdbc.queryForList(CHURCHES, new MapSqlParameterSource().addValue("today", today)
                .addValue("until", today.plusDays(BackgroundCheckService.EXPIRING_DAYS)), String.class);
        int sent = 0;
        for (String cid : churches) {
            try { if (remind(cid, today)) sent++; } catch (Exception e) {
                log.warn("Background-check reminder failed for one church ({})", e.getClass().getSimpleName());
            }
        }
        return sent;
    }

    private boolean remind(String cid, LocalDate today) {
        if (!subscriptions.isAccountActive(cid) || !subscriptions.isFeatureEnabled(cid, "volunteers")) return false;
        List<Map<String, Object>> due = new ArrayList<>();
        List<ReminderSentLog> claims = new ArrayList<>();
        for (Map<String, Object> v : service.expiringSoon(cid, today)) {
            ReminderSentLog claim = claim(cid, "member_" + v.get("memberId") + "_" + v.get("expiryDate"), today);
            if (claim != null) { due.add(v); claims.add(claim); }
        }
        if (due.isEmpty()) return false;
        List<String> to = jdbc.queryForList(ADMINS, new MapSqlParameterSource().addValue("cid", cid), String.class);
        int delivered = 0;
        String html = body(due, link());
        for (String address : to) {
            try {
                email.sendOrgEmailOrThrow(address.trim(), "Background checks expiring soon", html, cid);
                delivered++;
            } catch (Exception e) {
                log.warn("Background-check reminder to {} failed ({})", EmailMask.mask(address), e.getClass().getSimpleName());
            }
        }
        if (delivered == 0) {                                   // nobody was told: let tomorrow's run try again
            for (ReminderSentLog c : claims) try { sentLog.delete(c); } catch (Exception ignored) { /* stays claimed */ }
            return false;
        }
        return true;
    }

    String link() {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b + "/volunteers?tab=checks";
    }

    /** Names and expiry dates only. */
    static String body(List<Map<String, Object>> due, String link) {
        StringBuilder sb = new StringBuilder("<p>These volunteers have a background check that expires in the next ")
                .append(BackgroundCheckService.EXPIRING_DAYS).append(" days:</p><ul>");
        for (Map<String, Object> v : due) {
            sb.append("<li>").append(HtmlUtils.htmlEscape(String.valueOf(v.get("name")))).append(" — expires ")
              .append(LocalDate.parse(String.valueOf(v.get("expiryDate"))).format(DAY)).append("</li>");
        }
        sb.append("</ul><p>After the expiry date they are no longer suggested for roles that require a background check. ")
          .append("<a href=\"").append(link).append("\">Open Volunteers → Background checks</a> to record a new check.</p>");
        return sb.toString();
    }

    private ReminderSentLog claim(String clientId, String key, LocalDate today) {
        try {
            Integer already = jdbc.queryForObject(ANNOUNCED, new MapSqlParameterSource().addValue("cid", clientId).addValue("type", TYPE).addValue("key", key), Integer.class);
            if (already != null && already > 0) return null;      // this expiry date was announced on an earlier day
            ReminderSentLog row = new ReminderSentLog();
            row.setAppClientId(clientId);
            row.setReminderType(TYPE);
            row.setReferenceKey(key);
            row.setSentDate(today);
            return sentLog.saveAndFlush(row);
        } catch (Exception e) {
            return null;
        }
    }
}
