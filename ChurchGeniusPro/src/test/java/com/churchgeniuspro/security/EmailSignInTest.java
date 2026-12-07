package com.churchgeniuspro.security;

import com.churchgeniuspro.controller.LoginController;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.ChurchRegistration;
import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.ChurchRegistrationRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.repository.ServiceClientRepository;
import com.churchgeniuspro.repository.UserPermissionsRepository;
import com.churchgeniuspro.service.EmailLoginResolver;
import com.churchgeniuspro.service.LoginProtectionService;
import com.churchgeniuspro.service.SecurityAuditService;
import com.churchgeniuspro.util.AppClock;
import com.churchgeniuspro.util.PasswordUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sign in with email (2026-12-07). An email only FINDS logins; each login is opened by
 * its own password and by nothing else. These tests hold four things:
 * username sign-in is untouched, nothing about an account is revealed before its
 * password matched, the "Which account?" choice cannot be forged or reused, and the
 * chosen login lands in its own church with every ordinary check applied.
 */
@DisplayName("Sign in with email")
class EmailSignInTest {

    private static final String EMAIL = "pat@example.org";
    private static final String PASSWORD = "CorrectHorse7";
    private static final String OTHER_PASSWORD = "DifferentHorse9";
    private static final ObjectMapper JSON = new ObjectMapper();

    private LoginRepository loginRepo;
    private ServiceClientRepository serviceClientRepo;
    private FamilyMemberRepository familyMemberRepo;
    private LoginProtectionService protection;
    private EmailLoginResolver resolver;
    private final List<EmailLoginResolver.Candidate> linked = new ArrayList<>();
    private MockMvc mvc;
    private int nextId = 100;

    @BeforeEach
    void setUp() {
        loginRepo = mock(LoginRepository.class);
        serviceClientRepo = mock(ServiceClientRepository.class);
        familyMemberRepo = mock(FamilyMemberRepository.class);
        protection = mock(LoginProtectionService.class);
        when(protection.check(any(), anyString())).thenReturn(new LoginProtectionService.GuardResult(false, 0L, false));
        resolver = mock(EmailLoginResolver.class);
        when(resolver.resolve(EMAIL)).thenAnswer(i -> new ArrayList<>(linked));

        LoginController controller = new LoginController(
                loginRepo, mock(AppUserRepository.class), mock(ChurchRegistrationRepository.class),
                serviceClientRepo, mock(UserPermissionsRepository.class), familyMemberRepo,
                protection, mock(SecurityAuditService.class),
                mock(com.churchgeniuspro.service.DemoAccessService.class),
                mock(com.churchgeniuspro.service.RememberMeService.class),
                mock(com.churchgeniuspro.repository.PushSubscriptionRepository.class));
        controller.setEmailLogins(resolver);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    // ── fixtures: member-portal logins in different churches ────────────────

    private SignUp memberLogin(String username, String memberRef, String church, String churchLabel, String password) {
        SignUp s = new SignUp();
        s.setId(nextId++);
        s.setUsername(username);
        s.setPassword(PasswordUtil.encode(password));
        s.setClientId(memberRef);
        s.setChurch(false);
        s.setActive(true);
        s.setDeleted(false);
        when(loginRepo.findById(s.getId())).thenReturn(Optional.of(s));
        Family family = new Family();
        family.setAppClientId(church);
        FamilyMember fm = new FamilyMember();
        fm.setMemberRef(memberRef);
        fm.setFamily(family);
        fm.setFirstName("Pat");
        fm.setLastName("Member");
        when(familyMemberRepo.findByMemberRef(memberRef)).thenReturn(Optional.of(fm));
        subscription(church, AppClock.today().plusDays(30));
        linked.add(new EmailLoginResolver.Candidate(s, churchLabel, "Member portal"));
        return s;
    }

    private void subscription(String clientId, LocalDate end) {
        ServiceClient sc = new ServiceClient();
        sc.setClientId(clientId);
        sc.setSubscriptionType("PRO");
        sc.setStartDate(AppClock.today().minusDays(365));
        sc.setEndDate(end);
        sc.setStatus("Active");
        sc.setDeleteFlag(false);
        when(serviceClientRepo.findByClientId(clientId)).thenReturn(Optional.of(sc));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder login(String id, String password) {
        return post("/login").contentType("application/json")
                .content("{\"username\":\"" + id + "\",\"password\":\"" + password + "\"}");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder choose(String key) {
        return post("/api/auth/login-choice").contentType("application/json").content("{\"key\":\"" + key + "\"}");
    }

    // ── existing behaviour ──────────────────────────────────────────────────

    @Test
    @DisplayName("a value that IS a username signs in by username, even when it looks like an email; the email lookup is never consulted")
    void usernameWins() throws Exception {
        SignUp s = memberLogin(EMAIL, "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        when(loginRepo.findByUsernameAndDeletedFalse(EMAIL)).thenReturn(Optional.of(s));

        mvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("success"));
        verify(resolver, never()).resolve(anyString());

        mvc.perform(login(EMAIL, OTHER_PASSWORD)).andExpect(status().isUnauthorized());
        verify(resolver, never()).resolve(anyString());
    }

    @Test
    @DisplayName("a plain username that does not exist is never treated as an email")
    void plainUsernameUnchanged() throws Exception {
        mvc.perform(login("nobody", PASSWORD)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LoginProtectionService.GENERIC_FAILURE_MESSAGE));
        verify(resolver, never()).resolve(anyString());
        verify(protection).recordFailure(any(), eq("nobody"), eq(LoginProtectionService.REASON_UNKNOWN_USER), any(), eq("/login"));
    }

    // ── one account ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("one login for the email: signed in as that login, in its own church")
    void singleAccount() throws Exception {
        memberLogin("pat.m", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);

        MockHttpSession session = new MockHttpSession();
        MvcResult r = mvc.perform(login(EMAIL, PASSWORD).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.username").value("pat.m"))
                .andExpect(jsonPath("$.appClientId").value("CHR-A"))
                .andReturn();
        assertThat(r.getRequest().getSession(false).getAttribute("appClientId")).isEqualTo("CHR-A");
        assertThat(r.getRequest().getSession(false).getAttribute(LoginControllerAccess.CHOICE_ATTR)).isNull();
        // Failures counted against the typed email are cleared by the success.
        verify(protection).recordSuccess(any(), eq(EMAIL), eq("MBR-1"), eq("/login"));
    }

    @Test
    @DisplayName("unknown email and wrong password look identical, and both are counted like any failed sign-in")
    void failuresRevealNothing() throws Exception {
        String unknown = mvc.perform(login("ghost@example.org", PASSWORD)).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        memberLogin("pat.m", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        String wrong = mvc.perform(login(EMAIL, OTHER_PASSWORD)).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertThat(wrong).isEqualTo(unknown);
        assertThat(wrong).doesNotContain("Grace", "pat.m", "accounts", "choose");
        verify(protection).recordFailure(any(), eq("ghost@example.org"), anyString(), any(), eq("/login"));
        verify(protection).recordFailure(any(), eq(EMAIL), eq(LoginProtectionService.REASON_BAD_PASSWORD), any(), eq("/login"));
    }

    @Test
    @DisplayName("a throttled email is refused before any lookup")
    void blockedBeforeLookup() throws Exception {
        when(protection.check(any(), eq(EMAIL))).thenReturn(new LoginProtectionService.GuardResult(true, 60L, false));
        memberLogin("pat.m", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        mvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isTooManyRequests());
        verify(resolver, never()).resolve(anyString());
    }

    @Test
    @DisplayName("the ordinary checks still apply: an expired church refuses an email sign-in too")
    void expiredChurchStillRefused() throws Exception {
        memberLogin("pat.m", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        subscription("CHR-A", AppClock.today().minusDays(1));
        mvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("expired")));
    }

    // ── several accounts ────────────────────────────────────────────────────

    @Test
    @DisplayName("several logins, different passwords: only the one this password opens is used; the other is never mentioned")
    void differentPasswords() throws Exception {
        memberLogin("pat.grace", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        memberLogin("pat.hope", "MBR-2", "CHR-B", "Hope Church", OTHER_PASSWORD);

        String body = mvc.perform(login(EMAIL, OTHER_PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.username").value("pat.hope"))
                .andExpect(jsonPath("$.appClientId").value("CHR-B"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Grace", "pat.grace", "CHR-A");
    }

    @Test
    @DisplayName("several logins, same password: nothing is signed in until one is chosen, then exactly that church opens")
    void chooseAccount() throws Exception {
        memberLogin("pat.grace", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        memberLogin("pat.hope", "MBR-2", "CHR-B", "Hope Church", PASSWORD);
        memberLogin("pat.other", "MBR-3", "CHR-C", "Other Church", OTHER_PASSWORD);   // not opened by this password

        MockHttpSession session = new MockHttpSession();
        String body = mvc.perform(login(EMAIL, PASSWORD).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("choose"))
                .andExpect(jsonPath("$.accounts.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Other Church", "pat.other", "clientId", "MBR-");
        // Not signed in yet: no identity on the session.
        assertThat(session.getAttribute("clientId")).isNull();
        assertThat(session.getAttribute("username")).isNull();
        assertThat(session.getAttribute("role")).isNull();

        JsonNode accounts = JSON.readTree(body).get("accounts");
        String hopeKey = null;
        for (JsonNode a : accounts) if ("Hope Church".equals(a.get("churchName").asText())) hopeKey = a.get("key").asText();
        assertThat(hopeKey).isNotBlank();

        MvcResult done = mvc.perform(choose(hopeKey).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.username").value("pat.hope"))
                .andExpect(jsonPath("$.appClientId").value("CHR-B"))
                .andReturn();
        assertThat(done.getRequest().getSession(false).getAttribute("appClientId")).isEqualTo("CHR-B");
        assertThat(session.isInvalid()).isTrue();          // the pre-login session is replaced, as on every sign-in
    }

    @Test
    @DisplayName("a choice is single use, bound to its browser session, and a made-up key opens nothing")
    void choiceCannotBeForgedOrReused() throws Exception {
        memberLogin("pat.grace", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        memberLogin("pat.hope", "MBR-2", "CHR-B", "Hope Church", PASSWORD);

        // A made-up key consumes the choice: the real keys are dead afterwards.
        MockHttpSession s1 = new MockHttpSession();
        String body = mvc.perform(login(EMAIL, PASSWORD).session(s1)).andReturn().getResponse().getContentAsString();
        String realKey = JSON.readTree(body).get("accounts").get(0).get("key").asText();
        mvc.perform(choose("not-a-real-key").session(s1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.expired").value(true));
        mvc.perform(choose(realKey).session(s1)).andExpect(status().isUnauthorized());

        // A real key from one browser session is useless in another, and with no session at all.
        MockHttpSession s2 = new MockHttpSession();
        body = mvc.perform(login(EMAIL, PASSWORD).session(s2)).andReturn().getResponse().getContentAsString();
        realKey = JSON.readTree(body).get("accounts").get(0).get("key").asText();
        mvc.perform(choose(realKey).session(new MockHttpSession())).andExpect(status().isUnauthorized());
        mvc.perform(choose(realKey)).andExpect(status().isUnauthorized());
        // A login id is not a key.
        mvc.perform(choose("100").session(s2)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("a choice expires, and a password change in the meantime ends it")
    @SuppressWarnings("unchecked")
    void choiceExpires() throws Exception {
        SignUp grace = memberLogin("pat.grace", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        memberLogin("pat.hope", "MBR-2", "CHR-B", "Hope Church", PASSWORD);

        MockHttpSession s1 = new MockHttpSession();
        String body = mvc.perform(login(EMAIL, PASSWORD).session(s1)).andReturn().getResponse().getContentAsString();
        String key = JSON.readTree(body).get("accounts").get(0).get("key").asText();
        ((java.util.Map<String, Object>) s1.getAttribute(LoginControllerAccess.CHOICE_ATTR)).put("expires", System.currentTimeMillis() - 1);
        mvc.perform(choose(key).session(s1)).andExpect(status().isUnauthorized());

        MockHttpSession s2 = new MockHttpSession();
        body = mvc.perform(login(EMAIL, PASSWORD).session(s2)).andReturn().getResponse().getContentAsString();
        String graceKey = null;
        for (JsonNode a : JSON.readTree(body).get("accounts")) if ("pat.grace".equals(a.get("username").asText())) graceKey = a.get("key").asText();
        grace.setCredentialVersion(grace.getCredentialVersion() + 1);      // password changed elsewhere
        mvc.perform(choose(graceKey).session(s2)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the chosen login still passes the ordinary checks: an inactive one is refused")
    void chosenLoginIsChecked() throws Exception {
        SignUp grace = memberLogin("pat.grace", "MBR-1", "CHR-A", "Grace Chapel", PASSWORD);
        memberLogin("pat.hope", "MBR-2", "CHR-B", "Hope Church", PASSWORD);
        MockHttpSession s = new MockHttpSession();
        String body = mvc.perform(login(EMAIL, PASSWORD).session(s)).andReturn().getResponse().getContentAsString();
        String graceKey = null;
        for (JsonNode a : JSON.readTree(body).get("accounts")) if ("pat.grace".equals(a.get("username").asText())) graceKey = a.get("key").asText();
        grace.setActive(false);
        mvc.perform(choose(graceKey).session(s)).andExpect(status().isForbidden());
    }

    // ── the lookup itself ───────────────────────────────────────────────────

    @Test
    @DisplayName("the lookup follows only the three existing links, skips deleted logins, lists each login once and is capped")
    void resolverLinks() {
        AppUserRepository users = mock(AppUserRepository.class);
        FamilyMemberRepository members = mock(FamilyMemberRepository.class);
        ChurchRegistrationRepository churches = mock(ChurchRegistrationRepository.class);
        LoginRepository logins = mock(LoginRepository.class);
        EmailLoginResolver real = new EmailLoginResolver(users, members, churches, logins);

        ChurchRegistration cr = new ChurchRegistration();
        cr.setClientId("CHR-A"); cr.setChurchName("Grace Chapel"); cr.setEmail(EMAIL);
        when(churches.findByEmailIgnoreCaseAndDeleteFlagFalse(EMAIL)).thenReturn(List.of(cr));
        when(churches.findByClientIdAndDeleteFlagFalse("CHR-A")).thenReturn(Optional.of(cr));
        SignUp owner = new SignUp(); owner.setId(1); owner.setUsername("grace"); owner.setClientId("CHR-A"); owner.setDeleted(false);
        when(logins.findByClientId("CHR-A")).thenReturn(Optional.of(owner));

        AppUser staff = new AppUser(); staff.setUserId("USR-9"); staff.setClientId("CHR-A"); staff.setRole("Admin");
        when(users.findActiveByEmail(EMAIL)).thenReturn(List.of(staff));
        SignUp staffLogin = new SignUp(); staffLogin.setId(2); staffLogin.setUsername("pat.admin"); staffLogin.setClientId("USR-9"); staffLogin.setDeleted(false);
        when(logins.findActiveSignupByUserId("USR-9")).thenReturn(Optional.of(staffLogin));

        FamilyMember noLogin = new FamilyMember(); noLogin.setMemberRef(null);
        FamilyMember gone = new FamilyMember(); gone.setMemberRef("MBR-gone");
        SignUp deleted = new SignUp(); deleted.setId(3); deleted.setDeleted(true);
        when(logins.findActiveSignupByMemberRef("MBR-gone")).thenReturn(Optional.of(deleted));
        when(members.findActiveByEmail(EMAIL)).thenReturn(List.of(noLogin, gone));

        List<EmailLoginResolver.Candidate> out = real.resolve("  " + EMAIL + " ");
        assertThat(out).extracting(c -> c.login().getUsername()).containsExactly("grace", "pat.admin");
        assertThat(out.get(1).churchName()).isEqualTo("Grace Chapel");
        assertThat(out.get(1).role()).isEqualTo("Admin");

        assertThat(real.resolve("not-an-email")).isEmpty();
        assertThat(real.resolve(null)).isEmpty();
        assertThat(EmailLoginResolver.looksLikeEmail("grace.pastor_563130")).isFalse();
        verify(logins, never()).save(any());
    }

    @Test
    @DisplayName("the sign-in page offers email or username and builds the account list without innerHTML")
    void page() throws Exception {
        String html = java.nio.file.Files.readString(java.nio.file.Paths.get("src/main/resources/static/login.html"));
        assertThat(html).contains("Email or username", "Which account?", "/api/auth/login-choice", "Forgot Username?");
        String chooser = html.substring(html.indexOf("function showAccountChoice"), html.indexOf("async function chooseAccount"));
        assertThat(chooser).doesNotContain("innerHTML");
    }

    /** The session attribute name, kept in one place for these tests. */
    static final class LoginControllerAccess {
        static final String CHOICE_ATTR = "pendingLoginChoice";
    }
}
