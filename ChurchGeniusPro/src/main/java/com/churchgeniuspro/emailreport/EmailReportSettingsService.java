package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportAccess.Eligibility;
import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportClient;
import com.churchgeniuspro.hibernate.EmailReportSetting;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportClientRepository;
import com.churchgeniuspro.repository.EmailReportSettingRepository;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.PlatformSettingService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.VerificationStore;
import com.churchgeniuspro.util.EmailMask;
import com.churchgeniuspro.util.PublicSendLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Settings for the scheduled email reports (2026-12-25): each staff login's own switches and
 * delivery address, and the Service Admin's platform switch and pilot list.
 *
 * <p>Nothing here sends a report. The only email is the six-digit code that proves a changed
 * delivery address belongs to the person asking; until that code is entered the registered
 * address stays in use.
 */
@Service
public class EmailReportSettingsService {

    private static final Logger log = LoggerFactory.getLogger(EmailReportSettingsService.class);

    /** platform_setting key: {@code off} (default) | {@code pilot} | {@code on}. */
    public static final String STATE_KEY = "email_reports_state";
    public static final String OFF = "off", PILOT = "pilot", ON = "on";
    /** platform_setting key: how many staff logins may get a weekly / monthly / yearly report on one day (default 100). */
    public static final String LIMIT_KEY = "email_reports_daily_limit";
    public static final int DEFAULT_LIMIT = 100;
    /** platform_setting key: add a short local forecast to reports (default off). */
    public static final String WEATHER_KEY = "email_reports_weather";
    /** Plan feature key (SubscriptionFeatureCatalog). */
    public static final String FEATURE = "emailReports";

    /** The days a login's weekly, monthly and yearly reports arrive. {@code weekly}: 1 = Monday … 7 = Sunday. */
    public record Days(int weekly, int monthly, int yearlyMonth, int yearlyDay) {
        public static final Days STANDARD = new Days(7, 1, 1, 1);
        public String weeklyText()  { return DayOfWeek.of(weekly).getDisplayName(TextStyle.FULL, Locale.US) + " morning"; }
        public String monthlyText() { return "day " + monthly + " of each month"; }
        public String yearlyText()  { return Month.of(yearlyMonth).getDisplayName(TextStyle.FULL, Locale.US) + " " + yearlyDay; }
        /** The reports due on {@code today}, largest first; the daily report is always due. */
        public List<ReportFrequency> due(LocalDate today) {
            List<ReportFrequency> out = new ArrayList<>();
            if (today.getMonthValue() == yearlyMonth && today.getDayOfMonth() == yearlyDay) out.add(ReportFrequency.YEARLY);
            if (today.getDayOfMonth() == monthly) out.add(ReportFrequency.MONTHLY);
            if (today.getDayOfWeek().getValue() == weekly) out.add(ReportFrequency.WEEKLY);
            out.add(ReportFrequency.DAILY);
            return out;
        }
    }

    /** The eight switches, in the order the page shows them. */
    public static final List<String> FLAGS = List.of(
            "adminDaily", "adminWeekly", "adminMonthly", "adminYearly",
            "acctDaily", "acctWeekly", "acctMonthly", "acctYearly");

    static final String CODE_TYPE = "EMAIL_REPORT_ADDRESS";
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    /** A refusal the page shows as it is; {@code status} is the HTTP status. */
    public static class Refusal extends RuntimeException {
        private final int status;
        private final String code;
        public Refusal(int status, String code, String message) { super(message); this.status = status; this.code = code; }
        public int status() { return status; }
        public String code() { return code; }
    }

    private final EmailReportSettingRepository settings;
    private final EmailReportClientRepository clients;
    private final AppUserRepository users;
    private final ServiceClientRepository serviceClients;
    private final PlatformSettingService platform;
    private final VerificationStore codes;
    private final PublicSendLimiter limiter;
    private final EmailService email;

    public EmailReportSettingsService(EmailReportSettingRepository settings, EmailReportClientRepository clients,
                                      AppUserRepository users, ServiceClientRepository serviceClients,
                                      PlatformSettingService platform, VerificationStore codes,
                                      PublicSendLimiter limiter, EmailService email) {
        this.settings = settings;
        this.clients = clients;
        this.users = users;
        this.serviceClients = serviceClients;
        this.platform = platform;
        this.codes = codes;
        this.limiter = limiter;
        this.email = email;
    }

    private SubscriptionService subscriptions;

    /** The plan check. Setter-injected so the constructor and its callers are unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubscriptions(SubscriptionService subscriptions) { this.subscriptions = subscriptions; }

    // ── platform switch ─────────────────────────────────────────────────────

    /** {@code off}, {@code pilot} or {@code on}; anything unreadable is {@code off}. */
    public String state() {
        String v = platform.get(STATE_KEY).map(x -> x.trim().toLowerCase(Locale.ROOT)).orElse(OFF);
        return PILOT.equals(v) || ON.equals(v) ? v : OFF;
    }

    /** True when reports are switched on for this church. Unclear = off. */
    public boolean enabledFor(String clientId) {
        if (clientId == null || clientId.isBlank()) return false;
        try {
            String s = state();
            if (OFF.equals(s)) return false;
            if (subscriptions != null && !subscriptions.isFeatureEnabled(clientId, FEATURE)) return false;   // the church's plan
            if (ON.equals(s)) return true;
            return clients.findByAppClientId(clientId).map(EmailReportClient::isPilot).orElse(false);
        } catch (RuntimeException e) {
            log.warn("Email report switch could not be read ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    public Map<String, Object> adminView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state());
        List<Map<String, Object>> pilots = new ArrayList<>();
        for (EmailReportClient c : clients.findByPilotTrueOrderByAppClientIdAsc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("clientId", c.getAppClientId());
            m.put("churchName", serviceClients.findByClientId(c.getAppClientId()).map(EmailReportSettingsService::churchName).orElse(""));
            pilots.add(m);
        }
        out.put("pilots", pilots);
        out.put("dailyLimit", dailyLimit());
        out.put("weather", weatherOn());
        List<Map<String, Object>> exempt = new ArrayList<>();
        for (EmailReportClient c : clients.findByLimitExemptTrueOrderByAppClientIdAsc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("clientId", c.getAppClientId());
            m.put("churchName", serviceClients.findByClientId(c.getAppClientId()).map(EmailReportSettingsService::churchName).orElse(""));
            exempt.add(m);
        }
        out.put("exempt", exempt);
        return out;
    }

    public void setState(String state, String actor) {
        String v = state == null ? "" : state.trim().toLowerCase(Locale.ROOT);
        if (!OFF.equals(v) && !PILOT.equals(v) && !ON.equals(v)) throw new Refusal(400, "BAD_STATE", "Choose Off, Pilot or On.");
        platform.set(STATE_KEY, v, actor);
        log.info("Email reports switch set to '{}' by {}", v, actor);
    }

    public void setPilot(String clientId, boolean pilot, String actor) {
        String cid = clientId == null ? "" : clientId.trim();
        ServiceClient sc = cid.isEmpty() ? null : serviceClients.findByClientId(cid).orElse(null);
        if (sc == null || Boolean.TRUE.equals(sc.getDeleteFlag())) throw new Refusal(404, "NO_CLIENT", "No client has that Client ID.");
        EmailReportClient row = clients.findByAppClientId(cid).orElse(null);
        if (row == null) {
            if (!pilot) return;
            row = new EmailReportClient();
            row.setAppClientId(cid);
        }
        row.setPilot(pilot);
        row.setUpdatedBy(actor);
        row.setUpdatedAt(LocalDateTime.now());
        clients.save(row);
        log.info("Email reports pilot {} for client {} by {}", pilot ? "on" : "off", cid, actor);
    }

    /** How many staff logins may get a weekly / monthly / yearly report on one day. */
    public int dailyLimit() {
        try {
            int n = Integer.parseInt(platform.get(LIMIT_KEY).orElse("").trim());
            return n >= 1 && n <= 100000 ? n : DEFAULT_LIMIT;
        } catch (RuntimeException e) { return DEFAULT_LIMIT; }
    }

    public void setDailyLimit(Object value, String actor) {
        int n;
        try { n = value instanceof Number x ? x.intValue() : Integer.parseInt(String.valueOf(value).trim()); }
        catch (RuntimeException e) { throw new Refusal(400, "BAD_LIMIT", "Enter a whole number from 1 to 100000."); }
        if (n < 1 || n > 100000) throw new Refusal(400, "BAD_LIMIT", "Enter a whole number from 1 to 100000.");
        platform.set(LIMIT_KEY, String.valueOf(n), actor);
        log.info("Email reports daily limit set to {} by {}", n, actor);
    }

    public boolean weatherOn() {
        try { return "true".equalsIgnoreCase(platform.get(WEATHER_KEY).orElse("").trim()); }
        catch (RuntimeException e) { return false; }
    }

    public void setWeather(boolean on, String actor) {
        platform.set(WEATHER_KEY, String.valueOf(on), actor);
        log.info("Email reports weather set to {} by {}", on, actor);
    }

    /** A church the per-day limit does not apply to: standard days, not counted. Its assigned days are cleared. */
    public void setExempt(String clientId, boolean exempt, String actor) {
        String cid = clientId == null ? "" : clientId.trim();
        ServiceClient sc = cid.isEmpty() ? null : serviceClients.findByClientId(cid).orElse(null);
        if (sc == null || Boolean.TRUE.equals(sc.getDeleteFlag())) throw new Refusal(404, "NO_CLIENT", "No client has that Client ID.");
        EmailReportClient row = clients.findByAppClientId(cid).orElse(null);
        if (row == null) {
            if (!exempt) return;
            row = new EmailReportClient();
            row.setAppClientId(cid);
        }
        row.setLimitExempt(exempt);
        row.setWeeklyDay(null); row.setMonthlyDay(null); row.setYearlyMonth(null); row.setYearlyDay(null);   // assigned again on the next run
        row.setUpdatedBy(actor);
        row.setUpdatedAt(LocalDateTime.now());
        clients.save(row);
        log.info("Email reports limit override {} for client {} by {}", exempt ? "on" : "off", cid, actor);
    }

    // ── delivery days ───────────────────────────────────────────────────────

    /** The church's default days: those assigned to it, else the standard ones (Sunday, the 1st, 1 January). */
    public Days churchDays(String clientId) {
        EmailReportClient c = clients.findByAppClientId(clientId).orElse(null);
        return merge(Days.STANDARD, c == null ? null : c.getWeeklyDay(), c == null ? null : c.getMonthlyDay(),
                c == null ? null : c.getYearlyMonth(), c == null ? null : c.getYearlyDay());
    }

    /** One login's days: its own choice where it made one, else the church's. */
    public Days daysFor(String clientId, Integer userId) {
        EmailReportSetting r = settings.findByAppClientIdAndAppUserId(clientId, userId).orElse(null);
        Days church = churchDays(clientId);
        return r == null ? church : merge(church, r.getWeeklyDay(), r.getMonthlyDay(), r.getYearlyMonth(), r.getYearlyDay());
    }

    private static Days merge(Days base, Integer weekly, Integer monthly, Integer yearlyMonth, Integer yearlyDay) {
        int w = weekly != null && weekly >= 1 && weekly <= 7 ? weekly : base.weekly();
        int m = monthly != null && monthly >= 1 && monthly <= 28 ? monthly : base.monthly();
        boolean y = yearlyMonth != null && yearlyDay != null && yearlyMonth >= 1 && yearlyMonth <= 12 && yearlyDay >= 1 && yearlyDay <= 28;
        return new Days(w, m, y ? yearlyMonth : base.yearlyMonth(), y ? yearlyDay : base.yearlyDay());
    }

    private static String churchName(ServiceClient sc) {
        String n = sc.getChurchName();
        return n == null || n.isBlank() ? (sc.getName() == null ? "" : sc.getName()) : n;
    }

    // ── a login's own settings ──────────────────────────────────────────────

    /** Everything the settings page shows for one staff login. */
    public Map<String, Object> view(String clientId, Integer userId, Eligibility eligibility) {
        AppUser user = users.findByIdAndClientId(userId, clientId).orElse(null);
        EmailReportSetting row = settings.findByAppClientIdAndAppUserId(clientId, userId).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabledFor(clientId));
        out.put("eligible", eligibility.any());
        if (!eligibility.any()) out.put("reason", eligibility.reason());

        Map<String, Object> parts = new LinkedHashMap<>();
        for (Part part : Part.values()) {
            List<String> labels = new ArrayList<>();
            for (ReportSection s : eligibility.of(part)) labels.add(s.label());
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("label", part.label());
            p.put("available", !labels.isEmpty());
            p.put("sections", labels);
            parts.put(part == Part.ADMINISTRATIVE ? "administrative" : "accounting", p);
        }
        out.put("parts", parts);

        Map<String, Boolean> flags = new LinkedHashMap<>();
        for (String f : FLAGS) flags.put(f, flag(row, f));
        out.put("flags", flags);

        String registered = user == null || user.getEmail() == null ? "" : user.getEmail().trim();
        out.put("registeredEmail", registered);
        out.put("deliveryEmail", row != null && row.getDeliveryEmail() != null ? row.getDeliveryEmail() : registered);
        out.put("usingRegistered", row == null || row.getDeliveryEmail() == null);
        out.put("pendingEmail", pending(clientId, userId, row));
        Days days = daysFor(clientId, userId), church = churchDays(clientId);
        Map<String, Object> schedule = new LinkedHashMap<>();
        schedule.put("weekly", days.weeklyText());
        schedule.put("monthly", days.monthlyText());
        schedule.put("yearly", days.yearlyText());
        schedule.put("weeklyDay", row == null ? null : row.getWeeklyDay());        // null = the church's day
        schedule.put("monthlyDay", row == null ? null : row.getMonthlyDay());
        schedule.put("churchWeekly", DayOfWeek.of(church.weekly()).getDisplayName(TextStyle.FULL, Locale.US));
        schedule.put("churchMonthly", church.monthly());
        out.put("schedule", schedule);
        return out;
    }

    /** A pending address is shown only while its code can still be entered. */
    private String pending(String clientId, Integer userId, EmailReportSetting row) {
        if (row == null || row.getPendingEmail() == null) return null;
        String waiting = codes.getEmail(codeKey(clientId, userId), CODE_TYPE);
        return row.getPendingEmail().equalsIgnoreCase(waiting == null ? "" : waiting) ? row.getPendingEmail() : null;
    }

    static boolean flag(EmailReportSetting r, String name) {
        if (r == null) return true;                       // no row = everything on
        switch (name) {
            case "adminDaily":   return r.isAdminDaily();
            case "adminWeekly":  return r.isAdminWeekly();
            case "adminMonthly": return r.isAdminMonthly();
            case "adminYearly":  return r.isAdminYearly();
            case "acctDaily":    return r.isAcctDaily();
            case "acctWeekly":   return r.isAcctWeekly();
            case "acctMonthly":  return r.isAcctMonthly();
            case "acctYearly":   return r.isAcctYearly();
            default: return false;
        }
    }

    private static void setFlag(EmailReportSetting r, String name, boolean on) {
        switch (name) {
            case "adminDaily":   r.setAdminDaily(on); break;
            case "adminWeekly":  r.setAdminWeekly(on); break;
            case "adminMonthly": r.setAdminMonthly(on); break;
            case "adminYearly":  r.setAdminYearly(on); break;
            case "acctDaily":    r.setAcctDaily(on); break;
            case "acctWeekly":   r.setAcctWeekly(on); break;
            case "acctMonthly":  r.setAcctMonthly(on); break;
            case "acctYearly":   r.setAcctYearly(on); break;
            default: break;
        }
    }

    private EmailReportSetting rowFor(String clientId, Integer userId) {
        return settings.findByAppClientIdAndAppUserId(clientId, userId).orElseGet(() -> {
            EmailReportSetting r = new EmailReportSetting();
            r.setAppClientId(clientId);
            r.setAppUserId(userId);
            return r;
        });
    }

    /** Saves the switches named in {@code body}; any other key is ignored, a non-boolean value is refused. */
    public void saveFlags(String clientId, Integer userId, Map<String, Object> body) {
        Map<String, Boolean> changes = new LinkedHashMap<>();
        for (String f : FLAGS) {
            if (body == null || !body.containsKey(f)) continue;
            if (!(body.get(f) instanceof Boolean b)) throw new Refusal(400, "BAD_VALUE", "Each report can only be switched on or off.");
            changes.put(f, b);
        }
        boolean weekly = body != null && body.containsKey("weeklyDay"), monthly = body != null && body.containsKey("monthlyDay");
        Integer weeklyDay = weekly ? day(body.get("weeklyDay"), 7, "Choose a day of the week.") : null;
        Integer monthlyDay = monthly ? day(body.get("monthlyDay"), 28, "Choose a day from 1 to 28.") : null;
        if (changes.isEmpty() && !weekly && !monthly) throw new Refusal(400, "NOTHING", "Nothing to save.");
        EmailReportSetting row = rowFor(clientId, userId);
        changes.forEach((f, on) -> setFlag(row, f, on));
        if (weekly) row.setWeeklyDay(weeklyDay);
        if (monthly) row.setMonthlyDay(monthlyDay);
        row.setUpdatedAt(LocalDateTime.now());
        settings.save(row);
    }

    /** null (or blank) = back to the church's day; otherwise a whole number from 1 to {@code max}. */
    private static Integer day(Object v, int max, String message) {
        if (v == null || (v instanceof String t && t.isBlank())) return null;
        try {
            int n = v instanceof Number x ? x.intValue() : Integer.parseInt(v.toString().trim());
            if (n >= 1 && n <= max && !(v instanceof Double d && d != Math.rint(d))) return n;
        } catch (RuntimeException ignored) { /* refused below */ }
        throw new Refusal(400, "BAD_DAY", message);
    }

    // ── delivery address ────────────────────────────────────────────────────

    static String codeKey(String clientId, Integer userId) { return clientId + "#report-user-" + userId; }

    /**
     * Asks to deliver to {@code address}. The registered address needs no code; any other
     * is used only after the code sent to it is entered.
     *
     * @return {@code "REGISTERED"} when the registered address is now in use, {@code "CODE_SENT"} otherwise
     */
    public String requestAddress(String clientId, Integer userId, String address, String ip) {
        AppUser user = users.findByIdAndClientId(userId, clientId).orElse(null);
        if (user == null) throw new Refusal(404, "NO_LOGIN", "Your login was not found.");
        String addr = address == null ? "" : address.trim().toLowerCase(Locale.ROOT);
        if (addr.isEmpty() || addr.length() > 320 || !EMAIL.matcher(addr).matches()) {
            throw new Refusal(400, "BAD_EMAIL", "Please enter a valid email address.");
        }
        String registered = user.getEmail() == null ? "" : user.getEmail().trim();
        if (addr.equalsIgnoreCase(registered)) {
            useRegistered(clientId, userId);
            return "REGISTERED";
        }
        String limited = limiter.check(PublicSendLimiter.EMAIL_REPORT_ADDRESS_OTP, ip, addr, clientId);
        if (limited != null) throw new Refusal(429, "TOO_MANY", limited);

        String key = codeKey(clientId, userId);
        String code = codes.generateAndStore(key, CODE_TYPE, addr);
        try {
            // Account mail: addressed to the person asking, and they are waiting for it.
            email.sendAccountEmailOrThrow(addr, "Your Church Genius Pro email report verification code",
                    codeHtml(code, email.getChurchName(clientId)), clientId);
        } catch (Exception e) {
            codes.remove(key, CODE_TYPE);
            log.warn("Email report address code to {} could not be sent ({})", EmailMask.mask(addr), e.getClass().getSimpleName());
            throw new Refusal(502, "SEND_FAILED", "The verification email could not be sent. Please try again in a few minutes.");
        }
        EmailReportSetting row = rowFor(clientId, userId);
        row.setPendingEmail(addr);
        row.setUpdatedAt(LocalDateTime.now());
        settings.save(row);
        return "CODE_SENT";
    }

    /** Confirms the pending address with its code. A wrong code counts an attempt; five wrong codes discard it. */
    public void verifyAddress(String clientId, Integer userId, String code) {
        EmailReportSetting row = settings.findByAppClientIdAndAppUserId(clientId, userId).orElse(null);
        String key = codeKey(clientId, userId);
        String waiting = codes.getEmail(key, CODE_TYPE);
        if (row == null || row.getPendingEmail() == null || waiting == null || !waiting.equalsIgnoreCase(row.getPendingEmail())) {
            throw new Refusal(400, "NO_PENDING", "There is no address waiting to be verified. Enter the address again to get a new code.");
        }
        String c = code == null ? "" : code.trim();
        if (!c.matches("\\d{6}") || !codes.validate(key, CODE_TYPE, c)) {
            throw new Refusal(400, "BAD_CODE", "That code is not right, or it has expired. Check the email, or enter the address again to get a new code.");
        }
        codes.remove(key, CODE_TYPE);
        row.setDeliveryEmail(row.getPendingEmail());
        row.setPendingEmail(null);
        row.setUpdatedAt(LocalDateTime.now());
        settings.save(row);
    }

    /** Back to the registered address; drops any pending one. */
    public void useRegistered(String clientId, Integer userId) {
        codes.remove(codeKey(clientId, userId), CODE_TYPE);
        EmailReportSetting row = settings.findByAppClientIdAndAppUserId(clientId, userId).orElse(null);
        if (row == null || (row.getDeliveryEmail() == null && row.getPendingEmail() == null)) return;
        row.setDeliveryEmail(null);
        row.setPendingEmail(null);
        row.setUpdatedAt(LocalDateTime.now());
        settings.save(row);
    }

    /**
     * The address a report for this login goes to: the verified delivery address, else the
     * registered one; null when the login has neither. A pending address is never returned.
     */
    public String deliveryAddress(AppUser user) {
        if (user == null) return null;
        EmailReportSetting row = settings.findByAppClientIdAndAppUserId(user.getClientId(), user.getId()).orElse(null);
        String a = row != null && row.getDeliveryEmail() != null ? row.getDeliveryEmail() : user.getEmail();
        return a == null || a.isBlank() ? null : a.trim();
    }

    static String codeHtml(String code, String churchName) {
        String church = churchName == null || churchName.isBlank() ? "your church" : esc(churchName);
        return "<p>Hello,</p>"
             + "<p>Someone asked to receive the Church Genius Pro email reports for " + church + " at this address.</p>"
             + "<p>Your verification code is:</p>"
             + "<p style=\"font-size:26px;font-weight:700;letter-spacing:4px;margin:14px 0;\">" + esc(code) + "</p>"
             + "<p>Enter it on the Email Reports page within 10 minutes. If you did not ask for this, ignore this email: "
             + "nothing will be sent to this address.</p>";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
