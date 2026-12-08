package com.churchgeniuspro.care;

import com.churchgeniuspro.hibernate.ReminderSentLog;
import com.churchgeniuspro.repository.ReminderSentLogRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.EmailMask;
import com.churchgeniuspro.util.RoleGuard;
import com.churchgeniuspro.util.RolePermissionDefaults;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Monday care-list email (2026-12-08). Sent only to staff logins that switched it on
 * for themselves ({@code care_list_subscription}).
 *
 * <p>The email carries numbers and a link — never a name, and never the giving group, so
 * nothing personal sits in a mailbox. Before each send the login is checked again: still
 * there, still enabled, a role that can open Follow-Ups, the Follow-Ups permission still
 * on, and the church's account active with the Follow-ups feature in its plan. "Missed
 * lately" is counted only for a login that can also open Attendance. Nothing is sent when
 * every number is zero. One email per login per Monday, claimed through
 * {@code reminder_sent_log} (type {@code CARE_LIST}) and released if the send fails.
 */
@Service
public class CareListScheduler {

    private static final Logger log = LoggerFactory.getLogger(CareListScheduler.class);
    public static final String TYPE = "CARE_LIST";
    static final Set<String> ROLES = Set.of("SuperAdmin", "Admin", "User");   // the roles that can open /followups

    private final NamedParameterJdbcTemplate jdbc;
    private final CareListService service;
    private final UserPermissionsRepository permissions;
    private final ReminderSentLogRepository sentLog;
    private final EmailService email;
    private final SubscriptionService subscriptions;

    @Value("${care-list.email.enabled:true}")
    boolean enabled = true;

    @Value("${app.base-url:}")
    String baseUrl = "";

    public CareListScheduler(NamedParameterJdbcTemplate jdbc, CareListService service, UserPermissionsRepository permissions,
                             ReminderSentLogRepository sentLog, EmailService email, SubscriptionService subscriptions) {
        this.jdbc = jdbc;
        this.service = service;
        this.permissions = permissions;
        this.sentLog = sentLog;
        this.email = email;
        this.subscriptions = subscriptions;
    }

    @Scheduled(cron = "${scheduler.job.care-list-email:0 0 7 * * MON}", zone = "America/Chicago")
    public void run() {
        if (!enabled) return;
        try { runFor(AppClock.today()); } catch (Exception e) {
            log.warn("Care list email failed ({})", e.getClass().getSimpleName());
        }
    }

    /** @return number of emails sent. Does nothing on a day that is not a Monday. */
    public int runFor(LocalDate today) {
        if (today.getDayOfWeek() != DayOfWeek.MONDAY) return 0;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.app_client_id, u.id, u.email, u.role, u.privileges FROM care_list_subscription s "
                + "JOIN app_user u ON u.id = s.app_user_id AND u.client_id = s.app_client_id "
                + "WHERE u.delete_flag = false AND u.enabled = true ORDER BY s.app_client_id, u.id", Map.of());
        int sent = 0;
        for (Map<String, Object> r : rows) {
            try {
                if (send(r, today)) sent++;
            } catch (Exception e) {
                log.warn("Care list email failed login={} ({})", r.get("id"), e.getClass().getSimpleName());
            }
        }
        if (sent > 0) log.info("Care list emails: {} sent", sent);
        return sent;
    }

    /** What a stored login may be told by email. Giving is never included. */
    CareListService.Access access(String clientId, String role, Integer userId, String ownPrivileges) {
        if (role == null || !ROLES.contains(role)) return CareListService.Access.none();
        if (!subscriptions.isAccountActive(clientId) || !subscriptions.isFeatureEnabled(clientId, "followUps")) return CareListService.Access.none();
        String saved = permissions.findByAppUserId(userId).map(UserPermissions::getPermissions).orElse(ownPrivileges);
        String json = RolePermissionDefaults.effective(role, saved);
        if (!RoleGuard.pagePermissionAllows(json, "more.followups")) return CareListService.Access.none();
        boolean attendance = RoleGuard.pagePermissionAllows(json, "general.attendance") && subscriptions.isFeatureEnabled(clientId, "attendance");
        return new CareListService.Access(attendance, true, false, true);
    }

    private boolean send(Map<String, Object> r, LocalDate today) {
        String cid = String.valueOf(r.get("app_client_id"));
        Integer userId = ((Number) r.get("id")).intValue();
        String to = r.get("email") == null ? "" : String.valueOf(r.get("email")).trim();
        if (to.isEmpty()) return false;
        CareListService.Access access = access(cid, r.get("role") == null ? null : String.valueOf(r.get("role")), userId,
                r.get("privileges") == null ? null : String.valueOf(r.get("privileges")));
        if (!access.any()) return false;
        Map<String, Integer> counts = service.counts(cid, access, today);
        if (counts.values().stream().allMatch(n -> n == null || n == 0)) return false;

        ReminderSentLog claim = claim(cid, "user_" + userId, today);
        if (claim == null) return false;
        try {
            email.sendOrgEmailOrThrow(to, "Your care list for this week", body(counts, link()), cid);
            return true;
        } catch (Exception e) {
            log.warn("Care list email to {} failed ({})", EmailMask.mask(to), e.getClass().getSimpleName());
            release(claim);
            return false;
        }
    }

    String link() {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b + "/followups?tab=care";
    }

    /** Numbers and a link only — no names, no giving. */
    static String body(Map<String, Integer> counts, String link) {
        List<String> lines = new ArrayList<>();
        line(lines, counts.get("missed"), "regular attender has", "regular attenders have", "not been seen for three weeks or more");
        line(lines, counts.get("guests"), "recent guest has", "recent guests have", "no follow-up yet");
        line(lines, counts.get("dates"), "birthday or anniversary is", "birthdays and anniversaries are", "coming up in the next seven days");
        StringBuilder sb = new StringBuilder("<p>Here is this week's care list.</p><ul>");
        for (String l : lines) sb.append("<li>").append(l).append("</li>");
        sb.append("</ul><p><a href=\"").append(link).append("\">Open the care list</a> to see who they are and create follow-ups.</p>")
          .append("<p style=\"color:#666;font-size:12px\">You get this email on Mondays because you switched it on in Follow-Ups &rarr; Care list. ")
          .append("Switch it off there at any time. Names are shown only after you sign in.</p>");
        return sb.toString();
    }

    private static void line(List<String> out, Integer n, String one, String many, String tail) {
        if (n == null || n == 0) return;
        out.add("<strong>" + n + "</strong> " + (n == 1 ? one : many) + " " + tail + ".");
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
            log.warn("Care list email: could not release claim {}", claim.getReferenceKey());
        }
    }
}
