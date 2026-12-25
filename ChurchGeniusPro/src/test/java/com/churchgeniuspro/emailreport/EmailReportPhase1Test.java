package com.churchgeniuspro.emailreport;

import com.churchgeniuspro.emailreport.EmailReportAccess.Eligibility;
import com.churchgeniuspro.emailreport.EmailReportSettingsService.Refusal;
import com.churchgeniuspro.emailreport.ReportSection.Part;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.EmailReportClient;
import com.churchgeniuspro.hibernate.EmailReportSetting;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.EmailReportClientRepository;
import com.churchgeniuspro.repository.EmailReportSettingRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.service.AiAccessPolicy;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.PlatformSettingService;
import com.churchgeniuspro.service.SubscriptionService;
import com.churchgeniuspro.service.VerificationStore;
import com.churchgeniuspro.util.PublicSendLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 2026-12-25 — scheduled email reports, phase 1: who may receive which sections, each login's
 * own switches and delivery address, and the Service Admin switch. Nothing is sent in this
 * phase except the code that verifies a changed address.
 */
@DisplayName("Email reports, phase 1")
class EmailReportPhase1Test {

    static final String CID = "CHR-1";

    // ── fixtures ────────────────────────────────────────────────────────────

    static MockHttpServletRequest staff(String role, String privileges) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "u"); s.setAttribute("role", role);
        s.setAttribute("appUserId", 7); s.setAttribute("church", false);
        s.setAttribute("clientId", "USR-7"); s.setAttribute("appClientId", CID);
        if (privileges != null) s.setAttribute("privileges", privileges);
        MockHttpServletRequest r = new MockHttpServletRequest(); r.setSession(s); return r;
    }

    static AppUser user(String role, String privileges) {
        AppUser u = new AppUser();
        u.setId(7); u.setClientId(CID); u.setUserId("USR-7"); u.setRole(role);
        u.setEnabled(true); u.setEmail("pat@grace.test"); u.setPrivileges(privileges);
        return u;
    }

    final SubscriptionService subscriptions = mock(SubscriptionService.class);
    final UserPermissionsRepository permissions = mock(UserPermissionsRepository.class);
    final LoginRepository logins = mock(LoginRepository.class);
    final EmailReportAccess access = new EmailReportAccess(new AiAccessPolicy(), subscriptions, permissions, logins);

    final Map<String, EmailReportSetting> rows = new HashMap<>();
    final EmailReportSettingRepository settings = mock(EmailReportSettingRepository.class);
    final EmailReportClientRepository clients = mock(EmailReportClientRepository.class);
    final AppUserRepository users = mock(AppUserRepository.class);
    final ServiceClientRepository serviceClients = mock(ServiceClientRepository.class);
    final PlatformSettingService platform = mock(PlatformSettingService.class);
    final VerificationStore codes = mock(VerificationStore.class);
    final PublicSendLimiter limiter = mock(PublicSendLimiter.class);
    final EmailService email = mock(EmailService.class);
    final EmailReportSettingsService service = new EmailReportSettingsService(settings, clients, users, serviceClients, platform, codes, limiter, email);

    @BeforeEach
    void wire() {
        when(subscriptions.isAccountActive(CID)).thenReturn(true);
        when(permissions.findByAppUserId(any())).thenReturn(Optional.empty());
        SignUp login = new SignUp(); login.setUsername("pat");
        when(logins.findByClientId("USR-7")).thenReturn(Optional.of(login));
        when(settings.findByAppClientIdAndAppUserId(anyString(), any()))
                .thenAnswer(i -> Optional.ofNullable(rows.get(i.getArgument(0) + "/" + i.getArgument(1))));
        when(settings.save(any())).thenAnswer(i -> {
            EmailReportSetting r = i.getArgument(0);
            rows.put(r.getAppClientId() + "/" + r.getAppUserId(), r);
            return r;
        });
        when(users.findByIdAndClientId(7, CID)).thenReturn(Optional.of(user("Admin", null)));
        when(platform.get(anyString())).thenReturn(Optional.empty());
    }

    // ── access ──────────────────────────────────────────────────────────────

    @Test @DisplayName("every section follows a real page: its path is one the side menu knows")
    void sectionsFollowRealPages() {
        Map<String, Boolean> nav = new AiAccessPolicy().navAccess(staff("SuperAdmin", null), CID);
        for (ReportSection s : ReportSection.values()) {
            if (s.page() != null) assertThat(nav).as(s + " → " + s.page()).containsKey(s.page());
        }
    }

    @Test @DisplayName("a login gets only the parts and sections its pages allow")
    void partsFollowPermissions() {
        // Admin with Accounting unticked: administrative only.
        Eligibility admin = access.forRequest(staff("Admin", "{\"accounting\":false}"));
        assertThat(admin.has(Part.ADMINISTRATIVE)).isTrue();
        assertThat(admin.has(Part.ACCOUNTING)).as("no accounting page, no accounting report").isFalse();

        // Accountant with the Admin and General menus unticked: accounting only.
        Eligibility acct = access.forRequest(staff("Accountant", "{\"admin\":false,\"general\":false,\"more\":false,\"more.aiassistant\":false}"));
        assertThat(acct.has(Part.ACCOUNTING)).isTrue();
        assertThat(acct.of(Part.ADMINISTRATIVE)).isEmpty();

        // Accountant who keeps Families: an administrative report with Families, without Attendance.
        Eligibility mixed = access.forRequest(staff("Accountant", "{\"general\":false,\"more\":false}"));
        assertThat(mixed.of(Part.ADMINISTRATIVE)).contains(ReportSection.FAMILIES)
                .doesNotContain(ReportSection.ATTENDANCE, ReportSection.MEETINGS, ReportSection.FOLLOW_UPS);

        // One page unticked removes only its section.
        Eligibility noMeetings = access.forRequest(staff("Admin", "{\"general.meetings\":false}"));
        assertThat(noMeetings.sections()).doesNotContain(ReportSection.MEETINGS).contains(ReportSection.EVENTS);
    }

    @Test @DisplayName("Outreach alone never opens the accounting part")
    void outreachIsAnAddOnOnly() {
        Eligibility e = access.forRequest(staff("Admin", "{\"accounting\":false,\"general.outreach\":true}"));
        assertThat(e.sections()).contains(ReportSection.OUTREACH).doesNotContain(ReportSection.OUTREACH_SPENDING);
        assertThat(e.has(Part.ACCOUNTING)).isFalse();
    }

    @Test @DisplayName("church owner, member, kids, badge, NTAG and token sessions get nothing")
    void onlyOrdinaryStaffSessions() {
        MockHttpServletRequest church = staff("SuperAdmin", null); church.getSession().setAttribute("church", true);
        MockHttpServletRequest member = staff("Member", null); member.getSession().setAttribute("memberId", 5);
        MockHttpServletRequest temp = staff("Admin", null); temp.getSession().setAttribute("tempAccessId", 3);
        MockHttpServletRequest ntag = staff("Admin", null); ntag.getSession().setAttribute("ntagCredId", 3);
        MockHttpServletRequest token = staff("Admin", null); token.getSession().setAttribute("apiToken", true);
        for (MockHttpServletRequest r : List.of(church, member, temp, ntag, token, new MockHttpServletRequest())) {
            assertThat(EmailReportAccess.isStaffSession(r)).isFalse();
            assertThat(access.forRequest(r).any()).isFalse();
        }
        assertThat(EmailReportAccess.isStaffSession(staff("User", null))).isTrue();
    }

    @Test @DisplayName("a stored login is judged by its saved permissions, exactly like its live session")
    void storedLoginMatchesLiveSession() {
        String priv = "{\"accounting\":false,\"general.meetings\":false}";
        UserPermissions saved = new UserPermissions(); saved.setPermissions(priv);
        when(permissions.findByAppUserId(7)).thenReturn(Optional.of(saved));
        Eligibility stored = access.forUser(user("Admin", "{\"accounting\":true}"), CID);   // the older column is ignored when a saved map exists
        assertThat(stored.sections()).isEqualTo(access.forRequest(staff("Admin", priv)).sections());
        assertThat(stored.has(Part.ACCOUNTING)).isFalse();
    }

    @Test @DisplayName("disabled, deleted, other-church and sign-in-less logins, and inactive churches, get nothing")
    void storedLoginRefusals() {
        AppUser disabled = user("Admin", null); disabled.setEnabled(false);
        AppUser deleted = user("Admin", null); deleted.setDeleteFlag(true);
        assertThat(access.forUser(disabled, CID).any()).isFalse();
        assertThat(access.forUser(deleted, CID).any()).isFalse();
        assertThat(access.forUser(user("Admin", null), "CHR-2").any()).as("never across churches").isFalse();
        assertThat(access.forUser(null, CID).any()).isFalse();

        when(logins.findByClientId("USR-7")).thenReturn(Optional.empty());
        assertThat(access.forUser(user("Admin", null), CID).any()).isFalse();

        when(subscriptions.isAccountActive(CID)).thenReturn(false);
        assertThat(access.forRequest(staff("SuperAdmin", null)).any()).as("expired or inactive church").isFalse();
    }

    @Test @DisplayName("an access check that fails gives nothing, never everything")
    void failureMeansNothing() {
        when(subscriptions.isAccountActive(CID)).thenThrow(new IllegalStateException("db down"));
        assertThat(access.forRequest(staff("SuperAdmin", null)).any()).isFalse();
    }

    // ── switch ──────────────────────────────────────────────────────────────

    @Test @DisplayName("reports are off by default; pilot covers only listed churches; on covers all")
    void platformSwitch() {
        assertThat(service.state()).isEqualTo("off");
        assertThat(service.enabledFor(CID)).isFalse();

        when(platform.get(EmailReportSettingsService.STATE_KEY)).thenReturn(Optional.of("pilot"));
        when(clients.findByAppClientId(anyString())).thenReturn(Optional.empty());
        assertThat(service.enabledFor(CID)).isFalse();
        EmailReportClient pilot = new EmailReportClient(); pilot.setAppClientId(CID); pilot.setPilot(true);
        when(clients.findByAppClientId(CID)).thenReturn(Optional.of(pilot));
        assertThat(service.enabledFor(CID)).isTrue();
        assertThat(service.enabledFor("CHR-2")).isFalse();

        when(platform.get(EmailReportSettingsService.STATE_KEY)).thenReturn(Optional.of(" ON "));
        assertThat(service.enabledFor("CHR-2")).isTrue();
        assertThat(service.enabledFor(null)).isFalse();

        when(platform.get(EmailReportSettingsService.STATE_KEY)).thenReturn(Optional.of("yes please"));
        assertThat(service.state()).as("an unreadable value is off").isEqualTo("off");
        when(platform.get(EmailReportSettingsService.STATE_KEY)).thenThrow(new IllegalStateException("db down"));
        assertThat(service.enabledFor(CID)).isFalse();
    }

    @Test @DisplayName("Service Admin: only off, pilot or on is saved; a pilot church must exist")
    void adminChanges() {
        assertThatThrownBy(() -> service.setState("maybe", "sa")).isInstanceOf(Refusal.class);
        verify(platform, never()).set(anyString(), anyString(), anyString());
        service.setState("Pilot", "sa");
        verify(platform).set(EmailReportSettingsService.STATE_KEY, "pilot", "sa");

        when(serviceClients.findByClientId("CHR-9")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setPilot("CHR-9", true, "sa")).isInstanceOf(Refusal.class);
        ServiceClient sc = new ServiceClient(); sc.setClientId(CID);
        when(serviceClients.findByClientId(CID)).thenReturn(Optional.of(sc));
        when(clients.findByAppClientId(CID)).thenReturn(Optional.empty());
        service.setPilot(CID, false, "sa");
        verify(clients, never()).save(any());          // nothing to switch off, so no row is created
        service.setPilot(CID, true, "sa");
        verify(clients).save(any());
    }

    // ── a login's settings ──────────────────────────────────────────────────

    @Test @DisplayName("no row means every report is on and the registered address is used")
    void defaults() {
        Map<String, Object> v = service.view(CID, 7, access.forRequest(staff("Admin", null)));
        assertThat(v.get("enabled")).isEqualTo(false);
        assertThat(v.get("eligible")).isEqualTo(true);
        assertThat(((Map<?, ?>) v.get("flags")).toString()).doesNotContain("false").contains("adminDaily=true", "acctYearly=true");
        assertThat(v.get("deliveryEmail")).isEqualTo("pat@grace.test");
        assertThat(v.get("usingRegistered")).isEqualTo(true);
        assertThat(rows).as("reading creates no row").isEmpty();
    }

    @Test @DisplayName("switches: only the named ones change; anything but true or false is refused")
    void saveFlags() {
        service.saveFlags(CID, 7, Map.of("adminDaily", false, "appUserId", 99, "deliveryEmail", "x@evil.test"));
        EmailReportSetting r = rows.get(CID + "/7");
        assertThat(r.isAdminDaily()).isFalse();
        assertThat(r.isAdminWeekly()).isTrue();
        assertThat(r.isAcctYearly()).isTrue();
        assertThat(r.getDeliveryEmail()).as("the address cannot be set through the switches").isNull();
        assertThat(r.getAppUserId()).isEqualTo(7);
        assertThatThrownBy(() -> service.saveFlags(CID, 7, Map.of("adminDaily", "no"))).isInstanceOf(Refusal.class);
        assertThatThrownBy(() -> service.saveFlags(CID, 7, Map.of("other", true))).isInstanceOf(Refusal.class);
        assertThatThrownBy(() -> service.saveFlags(CID, 7, null)).isInstanceOf(Refusal.class);
    }

    @Test @DisplayName("a new address is used only after its code is entered")
    void addressNeedsItsCode() throws Exception {
        String key = EmailReportSettingsService.codeKey(CID, 7);
        when(codes.generateAndStore(key, EmailReportSettingsService.CODE_TYPE, "home@pat.test")).thenReturn("123456");
        assertThat(service.requestAddress(CID, 7, " Home@Pat.test ", "1.2.3.4")).isEqualTo("CODE_SENT");
        verify(email).sendAccountEmailOrThrow(eq("home@pat.test"), anyString(), org.mockito.ArgumentMatchers.contains("123456"), eq(CID));
        assertThat(service.deliveryAddress(user("Admin", null))).as("pending is never used").isEqualTo("pat@grace.test");

        when(codes.getEmail(key, EmailReportSettingsService.CODE_TYPE)).thenReturn("home@pat.test");
        when(codes.validate(key, EmailReportSettingsService.CODE_TYPE, "000000")).thenReturn(false);
        when(codes.validate(key, EmailReportSettingsService.CODE_TYPE, "123456")).thenReturn(true);
        assertThatThrownBy(() -> service.verifyAddress(CID, 7, "000000")).isInstanceOf(Refusal.class);
        assertThatThrownBy(() -> service.verifyAddress(CID, 7, "12345x")).isInstanceOf(Refusal.class);
        assertThat(service.deliveryAddress(user("Admin", null))).isEqualTo("pat@grace.test");

        service.verifyAddress(CID, 7, "123456");
        assertThat(service.deliveryAddress(user("Admin", null))).isEqualTo("home@pat.test");
        assertThat(rows.get(CID + "/7").getPendingEmail()).isNull();

        service.useRegistered(CID, 7);
        assertThat(service.deliveryAddress(user("Admin", null))).isEqualTo("pat@grace.test");
    }

    @Test @DisplayName("address refusals: bad address, rate limit, failed send, no pending code, another login's code")
    void addressRefusals() throws Exception {
        assertThatThrownBy(() -> service.requestAddress(CID, 7, "not-an-address", "ip")).isInstanceOf(Refusal.class);
        verifyNoInteractions(codes, email);

        when(limiter.check(any(), eq("ip"), eq("slow@pat.test"), eq(CID))).thenReturn("Too many requests.");
        assertThatThrownBy(() -> service.requestAddress(CID, 7, "slow@pat.test", "ip")).isInstanceOf(Refusal.class);
        verifyNoInteractions(email);

        String key = EmailReportSettingsService.codeKey(CID, 7);
        when(codes.generateAndStore(eq(key), anyString(), eq("down@pat.test"))).thenReturn("654321");
        doThrow(new IllegalStateException("smtp")).when(email).sendAccountEmailOrThrow(eq("down@pat.test"), anyString(), anyString(), eq(CID));
        assertThatThrownBy(() -> service.requestAddress(CID, 7, "down@pat.test", "ip2")).isInstanceOf(Refusal.class);
        verify(codes).remove(key, EmailReportSettingsService.CODE_TYPE);
        assertThat(rows).as("a failed send stores nothing").isEmpty();

        assertThatThrownBy(() -> service.verifyAddress(CID, 7, "123456")).isInstanceOf(Refusal.class);
        assertThat(EmailReportSettingsService.codeKey(CID, 8)).as("codes are per login").isNotEqualTo(key);

        // The registered address needs no code and sends nothing.
        assertThat(service.requestAddress(CID, 7, "PAT@grace.test", "ip3")).isEqualTo("REGISTERED");
        verify(email, never()).sendAccountEmailOrThrow(eq("pat@grace.test"), anyString(), anyString(), anyString());
    }

    // ── controller ──────────────────────────────────────────────────────────

    @Test @DisplayName("API: sign-in required, staff only, own row only; Service Admin endpoints need the Service Admin")
    void controllerGates() {
        EmailReportController c = new EmailReportController(service, access, limiter);
        assertThat(c.settings(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(401);
        MockHttpServletRequest church = staff("SuperAdmin", null); church.getSession().setAttribute("church", true);
        assertThat(c.settings(church).getStatusCode().value()).isEqualTo(403);
        assertThat(c.save(Map.of("adminDaily", false), church).getStatusCode().value()).isEqualTo(403);
        assertThat(c.page(church)).isEqualTo("forward:/access-denied.html");
        assertThat(c.page(new MockHttpServletRequest())).isEqualTo("redirect:/");
        assertThat(c.page(staff("User", null))).isEqualTo("forward:/emailReports.html");

        // The church and login come from the session; ids in the body are ignored.
        ResponseEntity<Map<String, Object>> saved = c.save(Map.of("acctDaily", false, "appUserId", 99, "appClientId", "CHR-2"), staff("Admin", null));
        assertThat(saved.getStatusCode().value()).isEqualTo(200);
        assertThat(rows.keySet()).containsExactly(CID + "/7");
        assertThat(c.save(Map.of("acctDaily", "x"), staff("Admin", null)).getStatusCode().value()).isEqualTo(400);

        assertThat(c.adminView(staff("SuperAdmin", null)).getStatusCode().value()).isEqualTo(403);
        assertThat(c.adminState(Map.of("state", "on"), staff("SuperAdmin", null)).getStatusCode().value()).isEqualTo(403);
        verify(platform, never()).set(anyString(), anyString(), anyString());
        MockHttpServletRequest sa = new MockHttpServletRequest(); MockHttpSession s = new MockHttpSession();
        s.setAttribute("role", "ServiceAdmin"); s.setAttribute("serviceAdminUsername", "ops"); sa.setSession(s);
        when(clients.findByPilotTrueOrderByAppClientIdAsc()).thenReturn(List.of());
        assertThat(c.adminState(Map.of("state", "on"), sa).getStatusCode().value()).isEqualTo(200);
        verify(platform).set(EmailReportSettingsService.STATE_KEY, "on", "ops");
        assertThat(c.adminPilot(Map.of("clientId", CID, "pilot", "yes"), sa).getStatusCode().value()).isEqualTo(400);
    }

    // ── wiring ──────────────────────────────────────────────────────────────

    @Test @DisplayName("phase 1 sends no report and adds nothing to existing tables")
    void wiring() throws Exception {
        Path main = Path.of("src/main/java/com/churchgeniuspro");
        try (var files = Files.walk(main.resolve("emailreport"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f);
                assertThat(src).as(f + " has no scheduled job yet").doesNotContain("@Scheduled");
                assertThat(src).as(f + " sends no church mail").doesNotContain("sendOrgEmail").doesNotContain("SmsService");
            }
        }
        String sql = Files.readString(Path.of("scripts/sql/migrate_production.sql"));
        String block = sql.substring(sql.indexOf("Scheduled email reports, phase 1"));
        assertThat(block).contains("CREATE TABLE IF NOT EXISTS email_report_setting", "CREATE TABLE IF NOT EXISTS email_report_client",
                "CREATE TABLE IF NOT EXISTS email_report_run").doesNotContain("ALTER TABLE").doesNotContain("DROP ").doesNotContain("UPDATE ");
        String session = Files.readString(main.resolve("controller/SessionController.java"));
        assertThat(session).contains("navAccess.put(\"/emailReports\", reportsLink)");
        String page = Files.readString(Path.of("src/main/resources/static/emailReports.html"));
        assertThat(page).contains("CGP_api('/api/email-reports/settings')").doesNotContain("innerHTML").doesNotContain("alert(");
    }
}
