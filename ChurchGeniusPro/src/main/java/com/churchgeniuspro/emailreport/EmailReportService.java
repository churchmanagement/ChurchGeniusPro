package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportAccess.Eligibility;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Report;
import com.churchgeniuspro.emailreport.EmailReportBuilder.Viewer;
import com.churchgeniuspro.emailreport.ReportFrequency.Period;
import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportSetting;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportSettingRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.service.EmailService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds and sends one staff login's report (2026-12-25). Used by the overnight job and by
 * "Send me a sample now". Every call re-checks what the login may see, from its saved
 * permissions, at that moment.
 */
@Service
public class EmailReportService {

    public enum Outcome {
        /** Delivered (or, for a Trial/Demo church, handled by its test-address rule). */
        SENT,
        /** The login may not receive a report, or switched this one off. */
        NOT_WANTED,
        /** Nothing happened in the period. */
        EMPTY,
        /** The login has no email address. */
        NO_ADDRESS
    }

    private final EmailReportAccess access;
    private final EmailReportSettingsService settings;
    private final EmailReportSettingRepository rows;
    private final EmailReportBuilder builder;
    private final LoginRepository logins;
    private final EmailService email;
    private final AppUserRepository users;
    private final String baseUrl;

    public EmailReportService(EmailReportAccess access, EmailReportSettingsService settings, EmailReportSettingRepository rows,
                              EmailReportBuilder builder, LoginRepository logins, EmailService email, AppUserRepository users,
                              @Value("${app.base-url}") String baseUrl) {
        this.access = access;
        this.settings = settings;
        this.rows = rows;
        this.builder = builder;
        this.logins = logins;
        this.email = email;
        this.users = users;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
    }

    /** The sections of the parts this login is both allowed and has left switched on for {@code f}. */
    List<ReportSection> wanted(AppUser user, String clientId, ReportFrequency f) {
        Eligibility e = access.forUser(user, clientId);
        if (!e.any()) return List.of();
        EmailReportSetting row = rows.findByAppClientIdAndAppUserId(clientId, user.getId()).orElse(null);
        List<ReportSection> out = new ArrayList<>();
        if (EmailReportSettingsService.flag(row, "admin" + f.label())) out.addAll(e.of(Part.ADMINISTRATIVE));
        if (EmailReportSettingsService.flag(row, "acct" + f.label())) out.addAll(e.of(Part.ACCOUNTING));
        return out;
    }

    /**
     * @param period the days covered; normally {@code f.periodFor(today)}
     * @param cache  shared by one overnight run (see {@link EmailReportBuilder#build})
     * @throws Exception when the mail could not be sent (the caller releases its claim)
     */
    public Outcome send(AppUser user, String clientId, ReportFrequency f, Period period, LocalDate today,
                        Map<String, List<String>> cache, boolean sample) throws Exception {
        List<ReportSection> sections = wanted(user, clientId, f);
        if (sections.isEmpty()) return Outcome.NOT_WANTED;
        SignUp login = user.getUserId() == null ? null : logins.findByClientId(user.getUserId()).orElse(null);
        if (login == null) return Outcome.NOT_WANTED;
        Viewer viewer = new Viewer(clientId, user.getId(), login.getUsername(), user.getRole(),
                login.getId() == null ? null : login.getId().longValue());
        Report report = builder.build(viewer, sections, period, today, cache);
        if (report.isEmpty()) return Outcome.EMPTY;
        String to = settings.deliveryAddress(user);
        if (to == null) return Outcome.NO_ADDRESS;
        String church = email.getChurchName(clientId);
        email.sendStaffReportOrThrow(to, EmailReportRenderer.subject(church, f, sample),
                EmailReportRenderer.html(church, user.getFirstName(), f, period, report, baseUrl + "/emailReports", sample),
                clientId, church);
        return Outcome.SENT;
    }

    /**
     * "Send me a sample now": yesterday's report for this login, or the last seven days when
     * nothing happened yesterday. Goes to the login's verified delivery address only.
     *
     * @return the sentence to show the person
     * @throws EmailReportSettingsService.Refusal when there is nothing to send or the send failed
     */
    public String sample(String clientId, Integer userId, LocalDate today) {
        AppUser user = users.findByIdAndClientId(userId, clientId).orElse(null);
        if (user == null) throw new EmailReportSettingsService.Refusal(404, "NO_LOGIN", "Your login was not found.");
        Outcome last = Outcome.NOT_WANTED;
        try {
            for (ReportFrequency f : new ReportFrequency[] { ReportFrequency.DAILY, ReportFrequency.WEEKLY }) {
                Outcome o = send(user, clientId, f, f.periodFor(today), today, new java.util.HashMap<>(), true);
                if (o == Outcome.SENT) return "A sample " + f.word() + " report is on its way to " + settings.deliveryAddress(user) + ".";
                if (o == Outcome.NO_ADDRESS) throw new EmailReportSettingsService.Refusal(409, "NO_ADDRESS", "Your login has no email address. Add one below first.");
                if (o == Outcome.EMPTY || last == Outcome.NOT_WANTED) last = o;
            }
        } catch (EmailReportSettingsService.Refusal r) {
            throw r;
        } catch (Exception e) {
            throw new EmailReportSettingsService.Refusal(502, "SEND_FAILED", "The sample could not be sent. Please try again in a few minutes.");
        }
        if (last == Outcome.EMPTY) throw new EmailReportSettingsService.Refusal(409, "EMPTY", "Nothing was recorded in the last seven days, so there is nothing to show yet.");
        throw new EmailReportSettingsService.Refusal(409, "NOT_WANTED", "Your daily and weekly reports are switched off, or your login has no page that a report covers.");
    }
}
