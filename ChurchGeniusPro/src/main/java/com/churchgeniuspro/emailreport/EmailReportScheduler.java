package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportService.Outcome;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportRun;
import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportRunRepository;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.EmailActionScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The overnight run of the scheduled email reports (2026-12-25, phase 2: daily reports).
 *
 * <p>02:45 Central, after the 02:20 / 02:30 jobs, with a second pass at 05:30 that only
 * picks up logins whose mail failed the first time. Does nothing while the Service Admin
 * switch is off. One church and one login at a time, each in its own try/catch, so one
 * failure never stops the rest. A login is claimed in {@code reminder_sent_log} (type
 * {@code EMAIL_REPORT}, key {@code user_<id>}) before its report is built, so it gets at
 * most one report a morning even if the job runs twice; the claim is released only when
 * the send failed. No more than {@code email-reports.max-per-night} emails leave in one
 * night; logins beyond that are counted as skipped and logged.
 */
@Component
public class EmailReportScheduler {

    private static final Logger log = LoggerFactory.getLogger(EmailReportScheduler.class);
    static final String TYPE = "EMAIL_REPORT";

    /** What one run did. */
    public record Result(int built, int sent, int skipped, int failed) {}

    private final EmailReportSettingsService settings;
    private final EmailReportService reports;
    private final SubscriptionService subscriptions;
    private final AppUserRepository users;
    private final ReminderSentLogRepository sentLog;
    private final EmailReportRunRepository runs;
    private final int maxPerNight;

    private LocalDate countedFor;
    private int sentThatDay;

    public EmailReportScheduler(EmailReportSettingsService settings, EmailReportService reports, SubscriptionService subscriptions,
                                AppUserRepository users, ReminderSentLogRepository sentLog, EmailReportRunRepository runs,
                                @Value("${email-reports.max-per-night:100}") int maxPerNight) {
        this.settings = settings;
        this.reports = reports;
        this.subscriptions = subscriptions;
        this.users = users;
        this.sentLog = sentLog;
        this.runs = runs;
        this.maxPerNight = maxPerNight;
    }

    @Scheduled(cron = "${scheduler.job.email-reports:0 45 2 * * *}", zone = "America/Chicago")
    public void nightly() { safeRun(); }

    @Scheduled(cron = "${scheduler.job.email-reports-retry:0 30 5 * * *}", zone = "America/Chicago")
    public void retry() { safeRun(); }

    private void safeRun() {
        try { runFor(AppClock.today()); }
        catch (Exception e) { log.error("Email reports: the run stopped ({})", e.getClass().getSimpleName()); }
    }

    /** One run for the morning of {@code today}. Safe to call twice. */
    public synchronized Result runFor(LocalDate today) {
        if (EmailReportSettingsService.OFF.equals(settings.state())) return new Result(0, 0, 0, 0);
        if (!today.equals(countedFor)) { countedFor = today; sentThatDay = 0; }
        long started = System.currentTimeMillis();
        int built = 0, sent = 0, skipped = 0, failed = 0;
        ReportFrequency f = ReportFrequency.DAILY;
        ReportFrequency.Period period = f.periodFor(today);
        Map<String, List<String>> cache = new HashMap<>();

        for (String cid : new TreeSet<>(subscriptions.activeAccountClientIds())) {
            try {
                if (!settings.enabledFor(cid)) continue;
                List<AppUser> staff = users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(cid);
                // One scope per church: a Trial/Demo church gets one test email for the night, not one per login.
                try (EmailActionScope scope = EmailActionScope.begin("email-reports:" + today)) {
                    for (AppUser u : staff) {
                        if (u == null || !u.isEnabled()) continue;
                        if (sentThatDay >= maxPerNight) { skipped++; continue; }
                        ReminderSentLog claim = claim(cid, "user_" + u.getId(), today);
                        if (claim == null) continue;                       // already handled this morning
                        try {
                            Outcome o = reports.send(u, cid, f, period, today, cache, false);
                            if (o == Outcome.SENT) { built++; sent++; sentThatDay++; }
                            else if (o == Outcome.NO_ADDRESS) { built++; skipped++; }
                        } catch (Exception e) {
                            failed++;
                            release(claim);
                            log.warn("Email reports: report for login {} of client {} was not sent ({})", u.getId(), cid, e.getClass().getSimpleName());
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Email reports: client {} was skipped ({})", cid, e.getClass().getSimpleName());
            }
        }
        if (sentThatDay >= maxPerNight && skipped > 0) {
            log.warn("Email reports: the nightly limit of {} was reached; {} login(s) were not sent a report", maxPerNight, skipped);
        }
        Result result = new Result(built, sent, skipped, failed);
        if (built + skipped + failed > 0) record(today, result, System.currentTimeMillis() - started);
        return result;
    }

    private void record(LocalDate today, Result r, long ms) {
        try {
            EmailReportRun run = new EmailReportRun();
            run.setRunDate(today);
            run.setBuilt(r.built()); run.setSent(r.sent()); run.setSkipped(r.skipped()); run.setFailed(r.failed());
            run.setDurationMs(ms);
            run.setCreatedAt(LocalDateTime.now());
            runs.save(run);
            log.info("Email reports: {} sent, {} skipped, {} failed in {} ms", r.sent(), r.skipped(), r.failed(), ms);
        } catch (Exception e) {
            log.warn("Email reports: the run summary was not saved ({})", e.getClass().getSimpleName());
        }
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
        try { sentLog.delete(claim); }
        catch (Exception e) { log.warn("Email reports: could not release claim {}", claim.getReferenceKey()); }
    }
}
