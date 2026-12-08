package com.churchgeniuspro.family;

import com.churchgeniuspro.controller.FamilyController;
import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.model.FamilyBO;
import com.churchgeniuspro.model.FamilyMemberBO;
import com.churchgeniuspro.repository.AppUserRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.service.FamilyService;
import com.churchgeniuspro.service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 2026-12-03 — Member Portal → My Family → Update: Category (Member / Guest / Visitor),
 * Inactive and Disable Alerts are the church's settings. The page greys them out and the
 * own-family save keeps what the church recorded, whatever the request carries.
 */
@DisplayName("Member Portal — Category, Inactive and Disable Alerts stay with the church")
class MemberPortalLockedSettingsTest {

    static final String CHURCH = "CHR-ours";
    static final int FAMILY = 10, HEAD = 42, SPOUSE = 43;

    FamilyService familyService = mock(FamilyService.class);
    FamilyMemberRepository memberRepo = mock(FamilyMemberRepository.class);
    SubscriptionService subscriptionService = mock(SubscriptionService.class);
    AppUserRepository appUserRepo = mock(AppUserRepository.class);
    FamilyController controller;

    @BeforeEach
    void setUp() {
        controller = new FamilyController(familyService, memberRepo, subscriptionService);
        ReflectionTestUtils.setField(controller, "appUserRepository", appUserRepo);
        Family own = new Family(); own.setId(FAMILY);
        FamilyMember head = new FamilyMember(); head.setId(HEAD); head.setFamily(own); head.setAppClientId(CHURCH);
        head.setRole("Head of Household"); head.setMemberType("Member"); head.setInactive(false); head.setDisableAlerts(false);
        FamilyMember spouse = new FamilyMember(); spouse.setId(SPOUSE); spouse.setFamily(own); spouse.setAppClientId(CHURCH);
        spouse.setRole("Spouse"); spouse.setMemberType("Guest"); spouse.setInactive(true); spouse.setDisableAlerts(true);
        when(memberRepo.findByIdAndTenant(eq(HEAD), eq(CHURCH))).thenReturn(Optional.of(head));
        when(memberRepo.findByIdAndTenant(eq(SPOUSE), eq(CHURCH))).thenReturn(Optional.of(spouse));
        Family saved = new Family(); saved.setId(FAMILY); saved.setMembers(new ArrayList<>());
        when(familyService.update(anyInt(), any(), anyString())).thenReturn(saved);
        when(familyService.isFamilyInactive(FAMILY, CHURCH)).thenReturn(false);
    }

    static FamilyMemberBO bo(Integer id, String role, String type, boolean inactive, boolean alertsOff) {
        FamilyMemberBO b = new FamilyMemberBO(); b.setId(id); b.setFirstName("X"); b.setLastName("Y"); b.setRole(role);
        b.setMemberType(type); b.setInactive(inactive); b.setDisableAlerts(alertsOff); b.setIncludeContributions(true);
        return b;
    }

    /** What a hand-made request would try: flip every protected setting. */
    static FamilyBO tampered() {
        FamilyBO f = new FamilyBO();
        f.setInactive(true);                                               // tries to make the whole family inactive
        f.setMembers(new ArrayList<>(List.of(
                bo(HEAD, "Head of Household", "Visitor", true, true),      // stored: Member, active, alerts on
                bo(SPOUSE, "Spouse", "Member", false, false),              // stored: Guest, inactive, alerts off
                bo(null, "Adult", "Visitor", true, true))));               // a person added from the portal
        return f;
    }

    static MockHttpServletRequest member(String privileges) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", CHURCH); s.setAttribute("username", "head@example.com");
        s.setAttribute("role", "Member"); s.setAttribute("memberId", HEAD);
        if (privileges != null) s.setAttribute("memberPrivileges", privileges);
        req.setSession(s);
        return req;
    }

    FamilyBO saved() {
        ArgumentCaptor<FamilyBO> cap = ArgumentCaptor.forClass(FamilyBO.class);
        verify(familyService).update(eq(FAMILY), cap.capture(), eq(CHURCH));
        return cap.getValue();
    }

    @Test
    @DisplayName("own-family save: stored values kept for the primary and family members; a new person is an active Member")
    void ownFamilyKeepsChurchSettings() {
        assertThat(controller.updateFamily(FAMILY, tampered(), member(null)).getStatusCode().value()).isEqualTo(200);
        FamilyBO bo = saved();
        assertThat(bo.isInactive()).as("the family's own Inactive flag is not changed").isFalse();
        FamilyMemberBO head = bo.getMembers().get(0), spouse = bo.getMembers().get(1), added = bo.getMembers().get(2);
        assertThat(head.getMemberType()).isEqualTo("Member");
        assertThat(head.isInactive()).isFalse();
        assertThat(head.isDisableAlerts()).isFalse();
        assertThat(spouse.getMemberType()).isEqualTo("Guest");
        assertThat(spouse.isInactive()).isTrue();
        assertThat(spouse.isDisableAlerts()).isTrue();
        assertThat(added.getMemberType()).isEqualTo("Member");
        assertThat(added.isInactive()).isFalse();
        assertThat(added.isDisableAlerts()).isFalse();
        assertThat(head.isIncludeContributions()).as("Include in Contributions stays editable").isTrue();
    }

    @Test
    @DisplayName("an inactive family stays inactive when a member saves")
    void inactiveFamilyStaysInactive() {
        when(familyService.isFamilyInactive(FAMILY, CHURCH)).thenReturn(true);
        FamilyBO f = tampered(); f.setInactive(false);
        controller.updateFamily(FAMILY, f, member(null));
        assertThat(saved().isInactive()).isTrue();
    }

    @Test
    @DisplayName("staff family managers and members the church granted Family edit are unchanged")
    void managersUnchanged() {
        controller.updateFamily(FAMILY, tampered(), member("{\"admin.family\":true,\"admin.family.edit\":true}"));
        FamilyBO granted = saved();
        assertThat(granted.isInactive()).isTrue();
        assertThat(granted.getMembers().get(0).getMemberType()).isEqualTo("Visitor");

        reset(familyService);
        Family saved = new Family(); saved.setId(FAMILY); saved.setMembers(new ArrayList<>());
        when(familyService.update(anyInt(), any(), anyString())).thenReturn(saved);
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("appClientId", CHURCH); s.setAttribute("clientId", CHURCH); s.setAttribute("username", "admin@example.com");
        s.setAttribute("role", "Admin"); s.setAttribute("appUserId", 7);
        req.setSession(s);
        when(appUserRepo.findById(7)).thenReturn(Optional.of(new AppUser()));
        assertThat(controller.updateFamily(FAMILY, tampered(), req).getStatusCode().value()).isEqualTo(200);
        FamilyBO staff = saved();
        assertThat(staff.getMembers().get(1).isInactive()).isFalse();
        assertThat(staff.getMembers().get(2).getMemberType()).isEqualTo("Visitor");
        verify(familyService, never()).isFamilyInactive(anyInt(), anyString());
    }

    @Test
    @DisplayName("page: the six controls are disabled, with the note, for the primary member and family members")
    void page() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/static/memberHome.html"));
        assertThat(html).contains("<select id=\"fePCategory\" disabled", "<select id=\"feMMCategory\" disabled");
        for (String id : List.of("fePInactive", "fePDisableAlerts", "feMMInactive", "feMMDisableAlerts")) {
            assertThat(html).as(id).contains("<input type=\"checkbox\" id=\"" + id + "\" disabled");
        }
        assertThat(html.split("Category, Inactive and Disable Alerts can only be changed by the church office\\.", -1).length - 1).isEqualTo(2);
        assertThat(html).contains("<input type=\"checkbox\" id=\"fePIncludeContrib\" style", "<input type=\"checkbox\" id=\"feMMIncludeContrib\" style");
    }
}
