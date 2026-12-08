package com.churchgeniuspro.mobile;

import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.hibernate.MemberMessage;
import com.churchgeniuspro.hibernate.PushSubscription;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.*;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.service.MemberAccountDeletionService;
import com.churchgeniuspro.service.PublicSubmissionNotificationService;
import com.churchgeniuspro.service.RememberMeService;
import com.churchgeniuspro.util.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Mobile Phase 2, M4: deleting a member's own account removes the LOGIN and what exists
 * only for it, and leaves the church's membership record untouched.
 */
class MemberAccountDeletionTest {

    static final String CHURCH = "CHR-1", REF = "MBR-abc", PW = "Secret#123";

    LoginRepository logins; FamilyMemberRepository members; MemberMessageRepository messages;
    MemberBlockRepository blocks; PushSubscriptionRepository push; RememberMeService rememberMe;
    MemberPreferenceRepository prefs; UserFavoriteRepository favs; DashboardPreferenceRepository dash;
    TrialTipStateRepository tips; PublicSubmissionNotificationService notifications; EmailService email;
    MemberAccountDeletionService svc;

    SignUp login; FamilyMember member; MemberMessage sent, received; PushSubscription sub;

    @BeforeEach
    void setUp() {
        logins = mock(LoginRepository.class); members = mock(FamilyMemberRepository.class);
        messages = mock(MemberMessageRepository.class); blocks = mock(MemberBlockRepository.class);
        push = mock(PushSubscriptionRepository.class); rememberMe = mock(RememberMeService.class);
        prefs = mock(MemberPreferenceRepository.class); favs = mock(UserFavoriteRepository.class);
        dash = mock(DashboardPreferenceRepository.class); tips = mock(TrialTipStateRepository.class);
        notifications = mock(PublicSubmissionNotificationService.class); email = mock(EmailService.class);
        svc = new MemberAccountDeletionService(logins, members, messages, blocks, push, rememberMe,
                prefs, favs, dash, tips, notifications, email);

        login = new SignUp(); login.setId(42); login.setUsername("ann"); login.setClientId(REF);
        login.setPassword(PasswordUtil.encode(PW)); login.setActive(true); login.setDeleted(false); login.setLinkGroup("grp");
        when(logins.findByClientId(REF)).thenReturn(Optional.of(login));
        when(logins.save(any())).thenAnswer(i -> i.getArgument(0));

        member = new FamilyMember(); member.setId(7); member.setAppClientId(CHURCH); member.setFirstName("Ann");
        member.setLastName("Able"); member.setEmail("ann@example.org"); member.setMemberRef(REF);
        when(members.findByIdAndTenant(7, CHURCH)).thenReturn(Optional.of(member));
        when(members.save(any())).thenAnswer(i -> i.getArgument(0));

        sent = new MemberMessage(); sent.setId(1L); sent.setSenderMemberId(7); sent.setRecipientMemberId(8); sent.setSenderName("Ann Able"); sent.setBody("hi");
        received = new MemberMessage(); received.setId(2L); received.setSenderMemberId(8); received.setRecipientMemberId(7); received.setSenderName("Bob"); received.setBody("hello");
        when(messages.findSent(7)).thenReturn(List.of(sent));
        when(messages.findInbox(7)).thenReturn(List.of(received));
        when(messages.save(any())).thenAnswer(i -> i.getArgument(0));

        sub = new PushSubscription(); sub.setUserKey(REF); sub.setActive(true);
        when(push.findByUserKeyAndActiveTrue(REF)).thenReturn(List.of(sub));
        when(prefs.findByMemberId(7)).thenReturn(Optional.empty());
        when(favs.findByClientIdAndUserRefOrderBySortOrderAscIdAsc(anyString(), anyString())).thenReturn(List.of());
        when(dash.findByUsernameAndClientId(anyString(), anyString())).thenReturn(Optional.empty());
        when(tips.findByClientIdAndUsername(anyString(), anyString())).thenReturn(List.of());
    }

    @Test
    @DisplayName("the login is closed (soft delete, restorable); the church's membership record is only stamped")
    void deletesLoginKeepsRecord() {
        MemberAccountDeletionService.Outcome out = svc.deleteOwnAccount(REF, 7, CHURCH, "ann", PW);
        assertThat(out.ok()).isTrue();
        assertThat(out.memberEmail()).isEqualTo("ann@example.org");

        // login
        assertThat(login.getDeleted()).isTrue();
        assertThat(login.getActive()).isFalse();
        assertThat(login.getPassword()).isEmpty();
        assertThat(login.getUsername()).startsWith("deleted-42-").isNotEqualTo("ann");
        // audit 2026-10-28 H2: the member ref is released so a re-registration never shares the key
        assertThat(login.getClientId()).isEqualTo(REF + "#deleted-42").isNotEqualTo(REF);
        assertThat(login.getLinkGroup()).isNull();
        verify(rememberMe).revokeAllFor(42);
        assertThat(sub.isActive()).isFalse();
        // soft delete (2026-12-03): what a Service Admin restore needs is kept on the row,
        // and nothing that belongs to the login is erased
        assertThat(login.getDeletedUsername()).isEqualTo("ann");
        assertThat(login.getDeletedKind()).isEqualTo("MEMBER");
        assertThat(login.getDeletedAt()).isNotNull();
        verify(blocks, never()).deleteAllInvolving(any(), any());
        verify(prefs, never()).delete(any());
        verify(favs, never()).delete(any());
        verify(dash, never()).delete(any());
        verify(tips, never()).delete(any());

        // chat
        assertThat(sent.getSenderName()).isEqualTo("Former member");
        assertThat(sent.getBody()).as("other person's inbox keeps the text").isEqualTo("hi");
        assertThat(sent.isDeletedBySender()).as("mailbox kept for a restore").isFalse();
        assertThat(received.isDeletedByRecipient()).isFalse();

        // the church's record: NOT deleted, NOT flagged, nothing but the stamp
        assertThat(member.isDeleteFlag()).isFalse();
        assertThat(member.getFirstName()).isEqualTo("Ann");
        assertThat(member.getEmail()).isEqualTo("ann@example.org");
        assertThat(member.getMemberRef()).isEqualTo(REF);
        assertThat(member.getPortalAccountDeletedAt()).isNotNull();
        verify(members, never()).delete(any());
        verify(members, never()).deleteById(any());

        verify(notifications).record(eq(CHURCH), eq(PublicSubmissionNotificationService.Type.ACCOUNT_DELETION), anyString(), contains("giving history"), eq(7L));
    }

    @Test
    @DisplayName("wrong password, non-member ref, unknown login, member of another church: nothing changes")
    void refusals() {
        assertThat(svc.deleteOwnAccount(REF, 7, CHURCH, "ann", "wrong").status()).isEqualTo(403);
        assertThat(svc.deleteOwnAccount("USR-1", 7, CHURCH, "ann", PW).status()).isEqualTo(403);
        assertThat(svc.deleteOwnAccount("MBR-nope", 7, CHURCH, "ann", PW).status()).isEqualTo(404);
        assertThat(svc.deleteOwnAccount(REF, 7, "CHR-OTHER", "ann", PW).status()).isEqualTo(404);
        assertThat(login.getDeleted()).isFalse();
        assertThat(login.getUsername()).isEqualTo("ann");
        assertThat(member.getPortalAccountDeletedAt()).isNull();
        verify(logins, never()).save(any());
        verifyNoInteractions(rememberMe, notifications);
    }

    @Test
    @DisplayName("confirmation email goes through account mail and never throws")
    void confirmation() {
        svc.sendConfirmation("ann@example.org", "<Ann>", CHURCH);
        verify(email).sendAccountEmail(eq("ann@example.org"), contains("deleted"), contains("&lt;Ann&gt;"), eq(CHURCH));
        doThrow(new RuntimeException("smtp down")).when(email).sendAccountEmail(anyString(), anyString(), anyString(), anyString());
        svc.sendConfirmation("ann@example.org", "Ann", CHURCH);   // must not propagate
        svc.sendConfirmation(null, "Ann", CHURCH);
    }

    /* ── the church removes a portal login (Accounts → Member Portal Users → 🗑), 2026-11-19 ── */

    @Test
    @DisplayName("church removes a portal login: the login is closed, the family record is not touched at all")
    void churchRemovesLoginOnly() {
        member.setDeleteFlag(false);
        MemberAccountDeletionService.Outcome out = svc.removeLoginByChurch(7, CHURCH);
        assertThat(out.ok()).isTrue();
        assertThat(out.memberName()).contains("Ann");

        assertThat(login.getDeleted()).isTrue();
        assertThat(login.getActive()).isFalse();
        assertThat(login.getPassword()).isEmpty();
        assertThat(login.getUsername()).startsWith("deleted-42-");
        assertThat(login.getClientId()).isEqualTo(REF + "#deleted-42");      // released: the person can register again
        assertThat(login.getLinkGroup()).isNull();
        verify(rememberMe).revokeAllFor(42);
        assertThat(sub.isActive()).isFalse();

        // the person stays in Families exactly as before
        verify(members, never()).save(any());
        assertThat(member.isDeleteFlag()).isFalse();
        assertThat(member.getMemberRef()).isEqualTo(REF);
        assertThat(member.getEmail()).isEqualTo("ann@example.org");
        assertThat(member.getPortalAccountDeletedAt()).isNull();
        // nothing else of theirs is removed, and nobody is notified or e-mailed
        verifyNoInteractions(messages, blocks, prefs, favs, dash, tips, notifications, email);
    }

    @Test
    @DisplayName("church removes a portal login: another church's member, a member with no login, or an already removed login → 404, nothing written")
    void churchRemoveRefusals() {
        when(members.findByIdAndTenant(7, "CHR-2")).thenReturn(Optional.empty());
        assertThat(svc.removeLoginByChurch(7, "CHR-2").status()).isEqualTo(404);
        assertThat(svc.removeLoginByChurch(null, CHURCH).status()).isEqualTo(404);
        assertThat(svc.removeLoginByChurch(7, " ").status()).isEqualTo(404);

        member.setMemberRef(null);
        assertThat(svc.removeLoginByChurch(7, CHURCH).status()).isEqualTo(404);
        member.setMemberRef(REF);
        login.setDeleted(true);
        MemberAccountDeletionService.Outcome gone = svc.removeLoginByChurch(7, CHURCH);
        assertThat(gone.status()).isEqualTo(404);
        assertThat(gone.error()).contains("no Member Portal login");

        verify(logins, never()).save(any());
        verify(rememberMe, never()).revokeAllFor(anyInt());
        assertThat(sub.isActive()).isTrue();
    }

    @Test
    @DisplayName("the endpoint behind the 🗑 button no longer flags the family member as deleted")
    void endpointIsLoginOnly() throws Exception {
        String c = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/churchgeniuspro/controller/AppUserController.java"));
        String h = c.substring(c.indexOf("@DeleteMapping(\"/api/members/{id}/soft-delete\")"));
        h = h.substring(0, h.indexOf("@PostMapping(\"/api/members/{id}/send-reset\")"));
        assertThat(h).contains("memberAccountDeletion.removeLoginByChurch(id, (String) session.getAttribute(\"clientId\"))")
                .contains("if (!isChurch) return ResponseEntity.status(403)")
                .doesNotContain("setDeleteFlag").doesNotContain("familyMemberRepository.save").doesNotContain("loginRepository.findAll()");
    }
}
