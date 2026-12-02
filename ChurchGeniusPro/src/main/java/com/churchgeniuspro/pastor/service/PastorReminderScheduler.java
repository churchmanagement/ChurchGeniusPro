package com.churchgeniuspro.pastor.service;

import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.pastor.PastorAccess;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.WebPushService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.EmailMask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * Sermon-preparation reminders (Pastor's Corner Phase D): 3 days, 1 day and on the day of a
 * sermon's preparation deadline, while the sermon is still a Draft, the owning pastor gets a push
 * notification (staff logins) and an email. Claim-before-send through {@code reminder_sent_log}
 * (type {@code PASTOR_PREP}, key {@code <sermon>_<deadline>_<days>}), released if every channel
 * fails; each sermon is isolated; churches whose account or plan is off are skipped.
 */
@Service
public class PastorReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(PastorReminderScheduler.class);
    public static final String TYPE = "PASTOR_PREP";
    static final List<Integer> DAYS = List.of(3, 1, 0);

    private final NamedParameterJdbcTemplate jdbc;
    private final ReminderSentLogRepository sentLog;
    private final EmailService email;
    private final WebPushService push;
    private final SubscriptionService subscriptions;

    @Value("${pastor.reminders.enabled:true}")
    boolean enabled = true;

    public PastorReminderScheduler(NamedParameterJdbcTemplate jdbc, ReminderSentLogRepository sentLog, EmailService email,
                                   WebPushService push, SubscriptionService subscriptions) {
        this.jdbc = jdbc;
        this.sentLog = sentLog;
        this.email = email;
        this.push = push;
        this.subscriptions = subscriptions;
    }

    @Scheduled(cron = "${scheduler.job.pastor-prep-reminders:0 15 7 * * *}", zone = "America/Chicago")
    public void run() {
        if (!enabled) return;
        try { runFor(AppClock.today()); } catch (Exception e) {
            log.warn("Pastor prep reminders failed ({})", e.getClass().getSimpleName());
        }
    }

    /** @return number of reminders sent */
    public int runFor(LocalDate today) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT s.id, s.app_client_id, s.owner_login_id, s.title, s.prep_deadline, s.preach_date,"
                        + " su.client_id AS login_ref, su.username, COALESCE(su.church, false) AS church FROM pc_sermon s"
                        + " JOIN signup su ON su.id = s.owner_login_id"
                        + " WHERE s.deleted_at IS NULL AND s.status = 'DRAFT' AND s.prep_deadline BETWEEN :t AND :t3"
                        + " AND COALESCE(su.deleted, false) = false",
                new MapSqlParameterSource("t", today).addValue("t3", today.plusDays(3)));
        int sent = 0;
        for (Map<String, Object> r : rows) {
            try {
                if (remind(r, today)) sent++;
            } catch (Exception e) {
                log.warn("Pastor prep reminder failed sermon={} ({})", r.get("id"), e.getClass().getSimpleName());
            }
        }
        if (sent > 0) log.info("Pastor prep reminders: {} sent", sent);
        return sent;
    }

    private boolean remind(Map<String, Object> r, LocalDate today) {
        LocalDate deadline = toDate(r.get("prep_deadline"));
        int days = (int) ChronoUnit.DAYS.between(today, deadline);
        if (!DAYS.contains(days)) return false;
        String cid = String.valueOf(r.get("app_client_id"));
        if (!subscriptions.isAccountActive(cid) || !subscriptions.isFeatureEnabled(cid, PastorAccess.FEATURE)) return false;
        long sermonId = ((Number) r.get("id")).longValue();
        String key = sermonId + "_" + deadline + "_" + days;
        ReminderSentLog claim = claim(cid, key, today);
        if (claim == null) return false;

        String title = String.valueOf(r.get("title"));
        String when = days == 0 ? "today" : days == 1 ? "tomorrow" : "in " + days + " days";
        String subject = "Sermon preparation due " + when + ": " + title;
        String url = "/pastorsCorner/sermon?id=" + sermonId;
        boolean ok = false;

        boolean church = Boolean.TRUE.equals(r.get("church"));
        String loginRef = r.get("login_ref") == null ? "" : String.valueOf(r.get("login_ref"));
        String to = null;
        if (church) {
            List<String> e = jdbc.queryForList("SELECT email FROM service_client WHERE client_id = :c", Map.of("c", cid), String.class);
            to = e.isEmpty() ? null : e.get(0);
        } else if (loginRef.startsWith("USR")) {
            List<String> e = jdbc.queryForList("SELECT email FROM app_user WHERE user_id = :u AND client_id = :c", Map.of("u", loginRef, "c", cid), String.class);
            to = e.isEmpty() ? null : e.get(0);
            try {
                push.logAndSendToUser(loginRef, cid, "staff", subject, "Open Pastor's Corner to finish the sermon.", url, "cgp-pastor-prep-" + sermonId);
                ok = true;
            } catch (Exception e2) {
                log.warn("Pastor prep push failed sermon={} ({})", sermonId, e2.getClass().getSimpleName());
            }
        }
        if (to == null && String.valueOf(r.get("username")).contains("@")) to = String.valueOf(r.get("username"));
        if (to != null && !to.isBlank()) {
            try {
                email.sendOrgEmailOrThrow(to, subject, body(title, deadline, toDate(r.get("preach_date")), url), cid);
                ok = true;
            } catch (Exception e) {
                log.warn("Pastor prep email to {} failed ({})", EmailMask.mask(to), e.getClass().getSimpleName());
            }
        }
        if (!ok) release(claim);
        return ok;
    }

    static String body(String title, LocalDate deadline, LocalDate preach, String url) {
        String t = esc(title);
        return "<p>This is a reminder that your sermon <strong>" + t + "</strong> is due for preparation on " + deadline + ".</p>"
                + (preach != null ? "<p>Preaching date: " + preach + ".</p>" : "")
                + "<p>It is still marked as a Draft. Open Pastor's Corner to continue: <a href=\"" + url + "\">" + t + "</a></p>"
                + "<p style=\"color:#666;font-size:12px\">You get this reminder because a preparation deadline is set on the sermon. Remove the deadline or mark the sermon Ready to stop it.</p>";
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static LocalDate toDate(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDate d) return d;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        return LocalDate.parse(String.valueOf(o).substring(0, 10));
    }

    private ReminderSentLog claim(String clientId, String key, LocalDate today) {
        try {
            if (sentLog.existsByAppClientIdAndReminderTypeAndReferenceKeyAndSentDate(clientId, TYPE, key, today)) return null;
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

    private void release(ReminderSentLog claim) {
        try { sentLog.delete(claim); } catch (Exception e) {
            log.warn("Pastor prep reminder: could not release claim {}", claim.getReferenceKey());
        }
    }
}
