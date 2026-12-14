package com.churchgeniuspro.textinbox;

import com.churchgeniuspro.controller.TextInboxController;
import com.churchgeniuspro.hibernate.ChurchSmsNumber;
import com.churchgeniuspro.hibernate.SmsInboxMessage;
import com.churchgeniuspro.hibernate.SmsOptIn;
import com.churchgeniuspro.repository.ChurchSmsNumberRepository;
import com.churchgeniuspro.repository.SmsInboxMessageRepository;
import com.churchgeniuspro.repository.SmsOptInRepository;
import com.churchgeniuspro.service.SmsService;
import com.churchgeniuspro.service.SmsService.SendOutcome;
import com.churchgeniuspro.textinbox.TextInboxService.InboxException;
import com.churchgeniuspro.util.PermissionCatalog;
import com.churchgeniuspro.util.RolePermissionDefaults;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Phase 19 (2026-12-08): two-way texting — access, rules, wiring. The queries run in Phase19TextInboxIT. */
@DisplayName("Phase 19 — two-way texting")
class TextInboxPhase19Test {

    // ---------------------------------------------------------------- access

    @Test
    @DisplayName("Admin and SuperAdmin: on unless unticked; other staff roles: only when ticked; church always")
    void accessRule() {
        assertThat(TextInboxAccess.allowed(true, null, null)).isTrue();
        for (String r : List.of("Admin", "SuperAdmin")) {
            assertThat(TextInboxAccess.allowed(false, r, null)).isTrue();
            assertThat(TextInboxAccess.allowed(false, r, "{\"general.reminders\":true}")).isTrue();          // saved before the key existed
            assertThat(TextInboxAccess.allowed(false, r, "{\"general.textinbox\":false}")).isFalse();
            assertThat(TextInboxAccess.allowed(false, r, "{\"general\":false,\"general.textinbox\":true}")).isFalse();
        }
        for (String r : List.of("User", "Accountant", "Limited")) {
            assertThat(TextInboxAccess.allowed(false, r, null)).isFalse();                                   // nothing saved
            assertThat(TextInboxAccess.allowed(false, r, "{\"general.reminders\":true}")).isFalse();         // key missing
            assertThat(TextInboxAccess.allowed(false, r, "{\"general.textinbox\":true}")).isTrue();
            assertThat(TextInboxAccess.allowed(false, r, "{\"general\":false,\"general.textinbox\":true}")).isFalse();
            assertThat(TextInboxAccess.allowed(false, r, "not json")).isFalse();
        }
        assertThat(TextInboxAccess.allowed(false, "Member", "{\"general.textinbox\":true}")).isFalse();
        assertThat(TextInboxAccess.allowed(false, null, "{\"general.textinbox\":true}")).isFalse();
    }

    private static MockHttpServletRequest session(String role, String privileges, Map<String, Object> extra) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", "C1"); s.setAttribute("clientId", "C1"); s.setAttribute("username", "ann"); s.setAttribute("role", role);
        // "just refreshed", so PermissionRefresher leaves the map alone
        s.setAttribute("privilegesRefreshedAt", System.currentTimeMillis());
        if (privileges != null) s.setAttribute("privileges", privileges);
        extra.forEach(s::setAttribute);
        req.setSession(s);
        return req;
    }

    @Test
    @DisplayName("sessions: member-portal, temporary and NTAG sessions never get the inbox; signed-out is refused")
    void sessions() {
        assertThat(TextInboxAccess.clientId(new MockHttpServletRequest())).isNull();
        assertThat(TextInboxAccess.clientId(session("Admin", null, Map.of("memberId", 7)))).isNull();
        assertThat(TextInboxAccess.clientId(session("Admin", null, Map.of("tempAccessId", 1L)))).isNull();
        assertThat(TextInboxAccess.clientId(session("Admin", null, Map.of("ntagCredId", 1L)))).isNull();
        assertThat(TextInboxAccess.clientId(session("Member", "{\"general.textinbox\":true}", Map.of()))).isNull();
    }

    @Test
    @DisplayName("the permission is on the Permissions screen and on by default for Admin and SuperAdmin only")
    void permissionKey() throws Exception {
        assertThat(PermissionCatalog.keys()).contains(TextInboxAccess.KEY);
        assertThat(RolePermissionDefaults.map("Admin")).containsEntry(TextInboxAccess.KEY, true);
        assertThat(RolePermissionDefaults.map("SuperAdmin")).containsEntry(TextInboxAccess.KEY, true);
        for (String r : List.of("User", "Accountant", "Limited"))
            assertThat(RolePermissionDefaults.map(r)).containsEntry(TextInboxAccess.KEY, false).containsEntry("general.reminders", true);
        String page = Files.readString(Paths.get("src/main/resources/static/viewUsers.html"));
        assertThat(page).contains("{ key: 'general.textinbox',     label: 'Text inbox',     standalone: true }")
                .contains("const ADMIN_DEFAULT_KEYS = ['general.textinbox', 'general.outreach'];")   // 2026-12-13: Outreach & Missions joined the list
                .contains("if (isOptInKey(key) || adminDefaultOff(role, key)) {");
    }

    // ---------------------------------------------------------------- service rules

    private record Fx(TextInboxService svc, ChurchSmsNumberRepository numbers, SmsInboxMessageRepository messages, SmsOptInRepository optIns, SmsService sms, NamedParameterJdbcTemplate jdbc) {}
    private static Fx fx() {
        ChurchSmsNumberRepository numbers = mock(ChurchSmsNumberRepository.class);
        SmsInboxMessageRepository messages = mock(SmsInboxMessageRepository.class);
        SmsOptInRepository optIns = mock(SmsOptInRepository.class);
        SmsService sms = mock(SmsService.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        ChurchSmsNumber n = new ChurchSmsNumber(); n.setAppClientId("C1"); n.setPhoneNumber("+19135550100"); n.setAssignedAt(LocalDateTime.now());
        when(numbers.findByPhoneNumber("+19135550100")).thenReturn(Optional.of(n));
        when(numbers.findByAppClientId("C1")).thenReturn(Optional.of(n));
        when(messages.save(any())).thenAnswer(i -> i.getArgument(0));
        when(optIns.findByPhoneNumberAndAppClientId(anyString(), anyString())).thenReturn(Optional.empty());
        when(sms.getFromNumber()).thenReturn("+18005550000");
        return new Fx(new TextInboxService(numbers, messages, optIns, sms, jdbc), numbers, messages, optIns, sms, jdbc);
    }

    @Test
    @DisplayName("keywords are never stored")
    void keywords() {
        for (String k : List.of("STOP", " stop ", "Yes", "START", "UNSTOP", "HELP", "info", "GIVE", "give 50", "Give $20.00", "QUIT", "END", "CANCEL", "UNSUBSCRIBE", "STOPALL"))
            assertThat(TextInboxService.isKeyword(k)).as(k).isTrue();
        for (String k : List.of("Yes I will be there", "Please stop by tomorrow", "Can you help me?", "given", ""))
            assertThat(TextInboxService.isKeyword(k)).as(k).isFalse();
    }

    @Test
    @DisplayName("a reply is kept only when it was sent to a church's own number; keywords, blanks and repeats are not")
    void receive() {
        Fx x = fx();
        assertThat(x.svc.receive("+19135550100", "+19135550199", " Running late ", "SM1")).isTrue();
        verify(x.messages).save(any(SmsInboxMessage.class));
        assertThat(x.svc.receive("+18005550000", "+19135550199", "hello", "SM2")).isFalse();       // the shared number
        assertThat(x.svc.receive(null, "+19135550199", "hello", "SM3")).isFalse();
        assertThat(x.svc.receive("+19135550100", "+19135550199", "STOP", "SM4")).isFalse();
        assertThat(x.svc.receive("+19135550100", "+19135550199", "  ", "SM5")).isFalse();
        assertThat(x.svc.receive("+19135550100", "not a number", "hello", "SM6")).isFalse();
        when(x.messages.existsByProviderSid("SM1")).thenReturn(true);
        assertThat(x.svc.receive("+19135550100", "+19135550199", "Running late", "SM1")).isFalse(); // Twilio delivered it twice
        verify(x.messages).save(any(SmsInboxMessage.class));                                        // still once
    }

    @Test
    @DisplayName("answering: only someone who texted first, never after STOP, through the normal send rules; a failed send stores nothing")
    void reply() {
        Fx x = fx();
        assertThatThrownBy(() -> x.svc.reply("C1", "+19135550199", "Hi", "ann")).isInstanceOf(InboxException.class).hasMessageContaining("not found");
        when(x.messages.existsByAppClientIdAndPhoneNumberAndDirection("C1", "+19135550199", "IN")).thenReturn(true);
        assertThatThrownBy(() -> x.svc.reply("C1", "+19135550199", "  ", "ann")).hasMessageContaining("Type a message");
        assertThatThrownBy(() -> x.svc.reply("C1", "+19135550199", "x".repeat(1601), "ann")).hasMessageContaining("too long");
        assertThatThrownBy(() -> x.svc.reply("C2", "+19135550199", "Hi", "ann")).hasMessageContaining("own texting number");
        verifyNoInteractions(x.sms);

        when(x.sms.sendForClient("C1", "+19135550199", "Hi")).thenReturn(SendOutcome.fail(SmsService.ALLOWANCE_SPENT_MSG));
        assertThatThrownBy(() -> x.svc.reply("C1", "+19135550199", "Hi", "ann")).hasMessageContaining("allowance");
        verify(x.messages, never()).save(any());

        when(x.sms.sendForClient("C1", "+19135550199", "Hi")).thenReturn(SendOutcome.ok());
        assertThat(x.svc.reply("C1", "(913) 555-0199", " Hi ", "ann")).containsEntry("direction", "OUT").containsEntry("body", "Hi").containsEntry("sentBy", "ann");

        SmsOptIn stopped = new SmsOptIn(); stopped.setConsent(false); stopped.setOptedOutAt(LocalDateTime.now());
        when(x.optIns.findByPhoneNumberAndAppClientId("+19135550199", "C1")).thenReturn(Optional.of(stopped));
        assertThatThrownBy(() -> x.svc.reply("C1", "+19135550199", "Hi again", "ann")).hasMessageContaining("STOP");
        verify(x.sms, never()).sendForClient("C1", "+19135550199", "Hi again");
    }

    @Test
    @DisplayName("assigning a number: a real church, a usable number, not the shared one, not another church's")
    void assign() {
        Fx x = fx();
        when(x.jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(1);
        assertThatThrownBy(() -> x.svc.assign(" ", "+19135550111", null, "sa")).hasMessageContaining("Choose a church");
        assertThatThrownBy(() -> x.svc.assign("C2", "12", null, "sa")).hasMessageContaining("usable");
        assertThatThrownBy(() -> x.svc.assign("C2", "+18005550000", null, "sa")).hasMessageContaining("shared");
        assertThatThrownBy(() -> x.svc.assign("C2", "+19135550100", null, "sa")).hasMessageContaining("another church");
        when(x.numbers.save(any())).thenAnswer(i -> { ChurchSmsNumber n = i.getArgument(0); n.setId(5L); return n; });
        assertThat(x.svc.assign("C2", "(913) 555-0111", " billed from Jan ", "sa")).containsEntry("phoneNumber", "+19135550111");
        when(x.jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(0);
        assertThatThrownBy(() -> x.svc.assign("NOPE", "+19135550112", null, "sa")).hasMessageContaining("church was not found");
    }

    @Test
    @DisplayName("every query names the church; the purge is by age only")
    void queries() {
        assertThat(TextInboxService.CONVERSATIONS).contains("m.app_client_id = :cid").contains("x.app_client_id = :cid");
        assertThat(TextInboxService.MEMBER_PHONES).contains("f.app_client_id = :cid").contains("fm.delete_flag = false");
        assertThat(TextInboxService.MARK_READ).contains("app_client_id = :cid").contains("phone_number = :phone");
        assertThat(TextInboxService.UNREAD).contains("app_client_id = :cid");
        assertThat(TextInboxService.PURGE).isEqualTo("DELETE FROM sms_inbox_message WHERE created_at < :before");
        assertThat(TextInboxService.RETENTION_MONTHS).isEqualTo(12);
    }

    // ---------------------------------------------------------------- controller

    @Test
    @DisplayName("inbox API: refused without the permission; the church is the session's; number assignment is Service Admin only")
    void controller() {
        TextInboxService svc = mock(TextInboxService.class);
        TextInboxController c = new TextInboxController(svc);
        for (MockHttpServletRequest req : List.of(session("User", null, Map.of()), session("Admin", "{\"general.textinbox\":false}", Map.of()),
                session("Admin", null, Map.of("memberId", 7)), new MockHttpServletRequest())) {
            assertThat(c.conversations(req).getStatusCode().value()).isEqualTo(403);
            assertThat(c.unread(req).getStatusCode().value()).isEqualTo(403);
            assertThat(c.thread("+19135550199", req).getStatusCode().value()).isEqualTo(403);
            assertThat(c.reply(new HashMap<>(Map.of("phone", "+19135550199", "body", "Hi")), req).getStatusCode().value()).isEqualTo(403);
        }
        for (MockHttpServletRequest req : List.of(session("Admin", null, Map.of()), session("SuperAdmin", null, Map.of()), new MockHttpServletRequest())) {
            assertThat(c.numbers(req).getStatusCode().value()).isEqualTo(401);
            assertThat(c.assign(new HashMap<>(Map.of("clientId", "C1", "phoneNumber", "+19135550100")), req).getStatusCode().value()).isEqualTo(401);
            assertThat(c.unassign(1L, req).getStatusCode().value()).isEqualTo(401);
        }
        verifyNoInteractions(svc);

        when(svc.reply(eq("C1"), eq("+19135550199"), eq("Hi"), eq("ann"))).thenReturn(Map.of("direction", "OUT"));
        assertThat(c.reply(new HashMap<>(Map.of("phone", "+19135550199", "body", "Hi", "appClientId", "OTHER")), session("Admin", null, Map.of())).getStatusCode().value()).isEqualTo(200);
        assertThat(c.reply(new HashMap<>(Map.of("phone", "+19135550199", "body", "Hi")), session("User", "{\"general.textinbox\":true}", Map.of())).getStatusCode().value()).isEqualTo(200);
        assertThat(c.page(new MockHttpServletRequest())).isEqualTo("redirect:/login");
        assertThat(c.page(session("User", null, Map.of()))).isEqualTo("forward:/access-denied.html");
        assertThat(c.page(session("Admin", null, Map.of()))).isEqualTo("forward:/textInbox.html");

        MockHttpServletRequest sa = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession(); s.setAttribute("role", "ServiceAdmin"); sa.setSession(s);
        when(svc.assignedNumbers()).thenReturn(List.of());
        assertThat(c.numbers(sa).getStatusCode().value()).isEqualTo(200);
        assertThat(c.conversations(sa).getStatusCode().value()).isEqualTo(403);          // the Service Admin cannot read a church's texts
    }

    // ---------------------------------------------------------------- sending from the church's number

    @Test
    @DisplayName("a church with its own number sends from it; everyone else, overrides and tenant-less sends are unchanged")
    void fromNumber() throws Exception {
        SmsService sms = new SmsService("", "", "+18005550000");
        java.lang.reflect.Method m = SmsService.class.getDeclaredMethod("fromFor", String.class, String.class);
        m.setAccessible(true);
        assertThat(m.invoke(sms, "C1", "+18005550000")).isEqualTo("+18005550000");                 // no repository wired
        ChurchSmsNumberRepository repo = mock(ChurchSmsNumberRepository.class);
        ChurchSmsNumber n = new ChurchSmsNumber(); n.setPhoneNumber("+19135550100");
        when(repo.findByAppClientId("C1")).thenReturn(Optional.of(n));
        when(repo.findByAppClientId("C2")).thenReturn(Optional.empty());
        when(repo.findByAppClientId("BOOM")).thenThrow(new IllegalStateException("db"));
        sms.setChurchNumberRepo(repo);
        assertThat(m.invoke(sms, "C1", "+18005550000")).isEqualTo("+19135550100");
        assertThat(m.invoke(sms, "C2", "+18005550000")).isEqualTo("+18005550000");
        assertThat(m.invoke(sms, null, "+18005550000")).isEqualTo("+18005550000");
        assertThat(m.invoke(sms, "C1", "+17775550000")).isEqualTo("+17775550000");                 // an explicit override wins
        assertThat(m.invoke(sms, "BOOM", "+18005550000")).isEqualTo("+18005550000");               // a lookup failure never loses the text
    }

    // ---------------------------------------------------------------- pages, migration

    @Test
    @DisplayName("pages: inbox page, one new side-menu link in General (groups unchanged), Service Admin card")
    void pages() throws Exception {
        String shell = Files.readString(Paths.get("src/main/resources/static/shell.js"));
        assertThat(shell).contains("{ id: 'general/text-inbox',   label: 'Text Inbox',   icon: '&#x1F4AC;', href: '/textInbox'   }");
        for (String group : List.of("{ id: 'general', label: 'General'", "{ id: 'activity', label: 'Activity Corner'"))
            assertThat(shell).contains(group);
        String page = Files.readString(Paths.get("src/main/resources/static/textInbox.html"));
        assertThat(page).contains("activePage: 'general/text-inbox'").contains("/api/text-inbox/reply").contains("support@churchgeniuspro.com");
        String sa = Files.readString(Paths.get("src/main/resources/static/serviceadminhome.html"));
        assertThat(sa).contains("id=\"smsNumbersCard\"").contains("/api/serviceadmin/sms-numbers");
        String session = Files.readString(Paths.get("src/main/java/com/churchgeniuspro/controller/SessionController.java"));
        assertThat(session).contains("navAccess.put(\"/textInbox\", textInbox);");
        assertThat(Files.readString(Paths.get("src/main/resources/static/sw.js"))).containsPattern("'cgp-v(6[5-9]|[7-9]\\d|\\d{3,})'");   // v65 or later
    }

    @Test
    @DisplayName("migration: two new tables, nothing that changes or removes existing data")
    void migration() throws Exception {
        String sql = Files.readString(Paths.get("scripts/sql/migrate_production.sql"));
        int at = sql.indexOf("Phase 19: two-way texting");
        assertThat(at).isPositive();
        int next = sql.indexOf("\n-- ──", sql.indexOf("\n-- ──", at) + 1);
        String mine = sql.substring(at, next < 0 ? sql.length() : next);
        assertThat(mine).contains("CREATE TABLE IF NOT EXISTS church_sms_number").contains("CREATE TABLE IF NOT EXISTS sms_inbox_message");
        String upper = mine.toUpperCase();
        assertThat(upper).doesNotContain("DROP ").doesNotContain("DELETE ").doesNotContain("UPDATE ").doesNotContain("ALTER TABLE");
    }
}
