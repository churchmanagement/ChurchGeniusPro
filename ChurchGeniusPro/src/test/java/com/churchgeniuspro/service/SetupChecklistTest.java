package com.churchgeniuspro.service;

import com.churchgeniuspro.controller.SetupChecklistController;
import com.churchgeniuspro.hibernate.ServiceClient;
import com.churchgeniuspro.repository.ServiceClientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The dashboard's "Getting started" checklist (2026-12-07). */
@DisplayName("Getting started checklist")
class SetupChecklistTest {

    /** The numbers each church has, keyed by church then by the entity counted. */
    private final Map<String, Map<String, Long>> data = new HashMap<>();
    private final List<String> askedFor = new ArrayList<>();
    private final Map<String, ServiceClient> clients = new HashMap<>();
    private SetupChecklistController controller;

    @BeforeEach
    void setUp() {
        ServiceClientRepository repo = mock(ServiceClientRepository.class);
        when(repo.findByClientId(anyString())).thenAnswer(i -> Optional.ofNullable(clients.get((String) i.getArgument(0))));
        SetupChecklistService service = new SetupChecklistService(repo) {
            @Override protected long count(String jpql, String clientId) {
                askedFor.add(clientId);
                assertThat(jpql).contains(":c");                       // every count is scoped to one church
                String entity = jpql.split(" from ")[1].split(" ")[0];
                return data.getOrDefault(clientId, Map.of()).getOrDefault(entity, 0L);
            }
        };
        controller = new SetupChecklistController(service);
        church("CHR-NEW", 5);
        church("CHR-OLD", 400);
    }

    private void church(String id, int ageDays) {
        ServiceClient sc = new ServiceClient();
        sc.setClientId(id);
        sc.setDeleteFlag(false);
        sc.setCreatedDate(LocalDateTime.now().minusDays(ageDays));
        clients.put(id, sc);
    }

    private static MockHttpServletRequest churchOwner(String clientId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.getSession(true).setAttribute("clientId", clientId);
        req.getSession().setAttribute("username", "owner");
        req.getSession().setAttribute("church", true);
        req.getSession().setAttribute("role", "church");
        return req;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> steps(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("steps");
    }

    @Test
    @DisplayName("a new church sees four steps, ticked from its own data only")
    void newChurch() {
        data.put("CHR-NEW", Map.of("FamilyMember", 12L, "AppUser", 1L));
        data.put("CHR-OLD", Map.of("Meeting", 9L, "Income", 50L, "AppUser", 7L));    // another church's data

        Map<String, Object> body = controller.checklist(churchOwner("CHR-NEW")).getBody();
        assertThat(body.get("applicable")).isEqualTo(true);
        assertThat(body.get("done")).isEqualTo(1L);
        assertThat(body.get("total")).isEqualTo(4);
        Map<String, Boolean> done = new HashMap<>();
        for (Map<String, Object> s : steps(body)) done.put((String) s.get("key"), (Boolean) s.get("done"));
        assertThat(done).containsEntry("people", true).containsEntry("team", false)
                .containsEntry("event", false).containsEntry("income", false);
        assertThat(askedFor).containsOnly("CHR-NEW");
        for (Map<String, Object> s : steps(body)) assertThat((String) s.get("href")).startsWith("/");
    }

    @Test
    @DisplayName("an event counts as well as a meeting; one user is the owner, two is a team")
    void stepRules() {
        data.put("CHR-NEW", Map.of("ChurchEvent", 1L, "AppUser", 2L));
        Map<String, Boolean> done = new HashMap<>();
        for (Map<String, Object> s : steps(controller.checklist(churchOwner("CHR-NEW")).getBody()))
            done.put((String) s.get("key"), (Boolean) s.get("done"));
        assertThat(done).containsEntry("event", true).containsEntry("team", true).containsEntry("people", false);
    }

    @Test
    @DisplayName("it disappears when everything is done, for an established church, and for anyone who is not an admin")
    void notShown() {
        data.put("CHR-NEW", Map.of("FamilyMember", 3L, "AppUser", 2L, "Meeting", 1L, "Income", 1L));
        assertThat(controller.checklist(churchOwner("CHR-NEW")).getBody().get("applicable")).isEqualTo(false);

        Map<String, Object> old = controller.checklist(churchOwner("CHR-OLD")).getBody();
        assertThat(old).containsEntry("applicable", false).doesNotContainKey("steps");

        MockHttpServletRequest staff = new MockHttpServletRequest();
        staff.getSession(true).setAttribute("clientId", "USR-1");
        staff.getSession().setAttribute("username", "vol");
        staff.getSession().setAttribute("role", "Volunteer");
        assertThat(controller.checklist(staff).getBody()).containsEntry("applicable", false).doesNotContainKey("steps");

        assertThat(controller.checklist(new MockHttpServletRequest()).getBody()).containsEntry("applicable", false);
    }

    @Test
    @DisplayName("the dashboard draws the server's answer and hides the card through the existing preference")
    void page() throws Exception {
        String html = java.nio.file.Files.readString(java.nio.file.Paths.get("src/main/resources/static/home.html"));
        assertThat(html).contains("data-sid=\"s-setup-checklist\"", "/api/setup-checklist", "inlineHideSection(SETUP_SID)");
        String draw = html.substring(html.indexOf("async function loadSetupChecklist"), html.indexOf("document.getElementById('setupHideBtn')"));
        assertThat(draw).doesNotContain("innerHTML");
    }
}
