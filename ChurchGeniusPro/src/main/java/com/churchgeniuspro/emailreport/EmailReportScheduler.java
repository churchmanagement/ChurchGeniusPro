package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportService.Outcome;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportClient;
import com.churchgeniuspro.hibernate.EmailReportRun;
import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportClientRepository;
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
 * The overnight run of the scheduled email reports (2026-12-25).
 *
 * <p>Each login gets at most ONE report a morning: the largest one due that day that is
 * actually sent (yearly, then monthly, then weekly, then daily). Weekly, monthly and yearly
 * reports arrive on the login's own day, else the church's. A church's days are assigned
 * once, the first time it is seen: the standard day (Sunday, the 1st, 1 January) unless that
 * would put more staff logins on one day than the Service Admin's limit, in which case the
 * next day with room. Churches the Service Admin exempted keep the standard days and are
 * not counted.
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
    private final EmailReportClientRepository clientRows;
    private final int maxPerNight;

    private LocalDate countedFor;
    private int sentThatDay;

    public EmailReportScheduler(EmailReportSettingsService settings, EmailReportService reports, SubscriptionService subscriptions,
                                AppUserRepository users, ReminderSentLogRepository sentLog, EmailReportRunRepository runs,
                                EmailReportClientRepository clientRows,
                                @Value("${email-reports.max-per-night:100}") int maxPerNight) {
        this.settings = settings;
        this.reports = reports;
        this.subscriptions = subscriptions;
        this.users = users;
        this.sentLog = sentLog;
        this.runs = runs;
        this.clientRows = clientRows;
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
        Map<String, List<String>> cache = new HashMap<>();

        for (String cid : new TreeSet<>(subscriptions.activeAccountClientIds())) {
            try {
                if (!settings.enabledFor(cid)) continue;
                List<AppUser> staff = users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(cid);
                assignDays(cid, staff);
                // One scope per church: a Trial/Demo church gets one test email for the night, not one per login.
                try (EmailActionScope scope = EmailActionScope.begin("email-reports:" + today)) {
                    for (AppUser u : staff) {
                        if (u == null || !u.isEnabled()) continue;
                        if (sentThatDay >= maxPerNight) { skipped++; continue; }
                        ReminderSentLog claim = claim(cid, "user_" + u.getId(), today);
                        if (claim == null) continue;                       // already handled this morning
                        try {
                            // The largest report due this morning that is actually sent; smaller ones are not sent as well.
                            for (ReportFrequency f : settings.daysFor(cid, u.getId()).due(today)) {
                                Outcome o = reports.send(u, cid, f, f.periodFor(today), today, cache, false);
                                if (o == Outcome.SENT) { built++; sent++; sentThatDay++; break; }
                                if (o == Outcome.NO_ADDRESS) { built++; skipped++; break; }
                            }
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

    /**
     * Gives a church its default days the first time it is seen (and again after the Service
     * Admin changes its override). Existing assignments are never moved.
     */
    void assignDays(String cid, List<AppUser> staff) {
        try {
            EmailReportClient row = clientRows.findByAppClientId(cid).orElse(null);
            if (row != null && (row.isLimitExempt() || row.getWeeklyDay() != null)) return;
            int mine = 0;
            for (AppUser u : staff) if (u != null && u.isEnabled()) mine++;
            int limit = settings.dailyLimit();
            int[] week = new int[8], month = new int[29], year = new int[367];
            for (EmailReportClient other : clientRows.findAll()) {
                if (other.isLimitExempt() || other.getWeeklyDay() == null || cid.equals(other.getAppClientId())) continue;
                int n = (int) users.countByClientIdAndDeleteFlagFalse(other.getAppClientId());
                week[clamp(other.getWeeklyDay(), 7)] += n;
                month[clamp(other.getMonthlyDay(), 28)] += n;
                year[dayOfYear(other.getYearlyMonth(), other.getYearlyDay())] += n;
            }
            int w = 7, m = 1, y = 1;
            for (int i = 0; i < 7; i++) { int d = (6 + i) % 7 + 1; if (week[d] + mine <= limit) { w = d; break; } }      // Sunday, Monday, …
            for (int d = 1; d <= 28; d++) { if (month[d] + mine <= limit) { m = d; break; } }
            for (int d = 1; d <= 365; d++) { if (LocalDate.ofYearDay(2025, d).getDayOfMonth() <= 28 && year[d] + mine <= limit) { y = d; break; } }
            if (row == null) { row = new EmailReportClient(); row.setAppClientId(cid); }
            LocalDate yd = LocalDate.ofYearDay(2025, y);
            row.setWeeklyDay(w); row.setMonthlyDay(m); row.setYearlyMonth(yd.getMonthValue()); row.setYearlyDay(yd.getDayOfMonth());
            row.setUpdatedBy("system"); row.setUpdatedAt(LocalDateTime.now());
            clientRows.save(row);
        } catch (Exception e) {
            log.warn("Email reports: days for client {} were not assigned; the standard days apply ({})", cid, e.getClass().getSimpleName());
        }
    }

    private static int clamp(Integer v, int max) { return v == null || v < 1 || v > max ? 1 : v; }

    private static int dayOfYear(Integer month, Integer day) {
        try { return LocalDate.of(2025, month == null ? 1 : month, day == null ? 1 : day).getDayOfYear(); }
        catch (RuntimeException e) { return 1; }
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
