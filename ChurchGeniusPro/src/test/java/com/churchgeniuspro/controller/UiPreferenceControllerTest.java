package com.churchgeniuspro.controller;

import com.churchgeniuspro.hibernate.UserUiPreference;
import com.churchgeniuspro.repository.UserUiPreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Per-login Genius launcher position (2026-12-23). */
class UiPreferenceControllerTest {

    private final List<UserUiPreference> rows = new ArrayList<>();
    private UiPreferenceController ctl;

    @BeforeEach
    void setUp() {
        UserUiPreferenceRepository repo = mock(UserUiPreferenceRepository.class);
        when(repo.findByClientIdAndUserRefAndPrefKey(any(), any(), any())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.getClientId().equals(inv.getArgument(0)) && r.getUserRef().equals(inv.getArgument(1))
                        && r.getPrefKey().equals(inv.getArgument(2))).findFirst());
        when(repo.save(any())).thenAnswer(inv -> { UserUiPreference p = inv.getArgument(0); if (!rows.contains(p)) rows.add(p); return p; });
        doAnswer(inv -> { rows.remove((UserUiPreference) inv.getArgument(0)); return null; }).when(repo).delete(any());
        ctl = new UiPreferenceController(repo);
    }

    private static MockHttpServletRequest staff(String user, String client) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", user); s.setAttribute("appClientId", client); s.setAttribute("role", "Admin");
        r.setSession(s);
        return r;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<?> e) { return (Map<String, Object>) e.getBody(); }

    @Test
    void noSavedPosition_returnsNullValue() {
        Map<String, Object> b = body(ctl.get(staff("ann@x.org", "CGP-1"), "ga-fab"));
        assertEquals(true, b.get("enabled"));
        assertNull(b.get("value"));
    }

    @Test
    void savedPosition_isReturnedForThatLoginOnly() {
        assertEquals(200, ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("fx", 0.25, "fy", 0.5)).getStatusCode().value());
        Map<?, ?> v = (Map<?, ?>) body(ctl.get(staff("ann@x.org", "CGP-1"), "ga-fab")).get("value");
        assertEquals(0.25, v.get("fx")); assertEquals(0.5, v.get("fy"));
        assertNull(body(ctl.get(staff("bob@x.org", "CGP-1"), "ga-fab")).get("value"), "another login keeps its own (none)");
        assertNull(body(ctl.get(staff("ann@x.org", "CGP-2"), "ga-fab")).get("value"), "same username in another church is separate");
    }

    @Test
    void saveAgain_updatesTheSameRow_andClearRemovesIt() {
        ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("fx", 0.1, "fy", 0.1));
        ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("fx", 0.9, "fy", 0.0));
        assertEquals(1, rows.size());
        assertEquals(0.9, ((Map<?, ?>) body(ctl.get(staff("ann@x.org", "CGP-1"), "ga-fab")).get("value")).get("fx"));
        ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("clear", true));
        assertTrue(rows.isEmpty());
    }

    @Test
    void invalidValues_areRefused() {
        assertEquals(400, ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("fx", 1.5, "fy", 0.2)).getStatusCode().value());
        assertEquals(400, ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of("fx", "abc", "fy", 0.2)).getStatusCode().value());
        assertEquals(400, ctl.save(staff("ann@x.org", "CGP-1"), "ga-fab", Map.of()).getStatusCode().value());
        assertEquals(404, ctl.get(staff("ann@x.org", "CGP-1"), "other").getStatusCode().value());
        assertTrue(rows.isEmpty());
    }

    @Test
    void temporaryAccessSession_isDeviceOnly() {
        MockHttpServletRequest r = staff("temp@x.org", "CGP-1");
        r.getSession().setAttribute("tempAccessId", 7L);
        assertEquals(false, body(ctl.get(r, "ga-fab")).get("enabled"));
        assertEquals(403, ctl.save(r, "ga-fab", Map.of("fx", 0.2, "fy", 0.2)).getStatusCode().value());
    }

    @Test
    void memberPortalLogin_isKeptPerMember() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("username", "mem@x.org"); s.setAttribute("appClientId", "CGP-1"); s.setAttribute("role", "Member"); s.setAttribute("memberId", 42L);
        r.setSession(s);
        assertEquals(200, ctl.save(r, "ga-fab", Map.of("fx", 0.3, "fy", 0.7)).getStatusCode().value());
        assertEquals("member:42", rows.get(0).getUserRef());
    }

    @Test
    void notLoggedIn_is401() {
        assertEquals(401, ctl.get(new MockHttpServletRequest(), "ga-fab").getStatusCode().value());
    }
}
