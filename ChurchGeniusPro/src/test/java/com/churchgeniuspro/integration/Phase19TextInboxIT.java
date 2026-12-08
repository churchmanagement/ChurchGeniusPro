package com.churchgeniuspro.integration;

import com.churchgeniuspro.hibernate.Family;
import com.churchgeniuspro.hibernate.FamilyMember;
import com.churchgeniuspro.repository.ChurchSmsNumberRepository;
import com.churchgeniuspro.repository.FamilyMemberRepository;
import com.churchgeniuspro.repository.FamilyRepository;
import com.churchgeniuspro.repository.SmsInboxMessageRepository;
import com.churchgeniuspro.repository.SmsOptInRepository;
import com.churchgeniuspro.service.SmsService;
import com.churchgeniuspro.service.SmsService.SendOutcome;
import com.churchgeniuspro.textinbox.TextInboxService;
import com.churchgeniuspro.textinbox.TextInboxService.InboxException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Phase 19 (2026-12-08) on a real PostgreSQL with two churches: assigning numbers, keeping
 * replies for the right church, reading, answering, and the twelve-month purge. Twilio is
 * replaced by a stand-in; no text is sent.
 */
@EnabledIf("com.churchgeniuspro.integration.Phase19TextInboxIT#databaseAvailable")
@ActiveProfiles("it")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = { "app.base-url=http://localhost" })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Phase 19 — two-way texting on PostgreSQL (two churches)")
class Phase19TextInboxIT {

    static PostgreSQLContainer<?> POSTGRES;

    static boolean databaseAvailable() {
        if (System.getenv("CGP_IT_JDBC_URL") != null) return true;
        try { return DockerClientFactory.instance().isDockerAvailable(); } catch (Throwable t) { return false; }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        String url = System.getenv("CGP_IT_JDBC_URL");
        if (url != null) {
            r.add("spring.datasource.url", () -> url);
            r.add("spring.datasource.username", () -> System.getenv().getOrDefault("CGP_IT_JDBC_USER", "postgres"));
            r.add("spring.datasource.password", () -> System.getenv().getOrDefault("CGP_IT_JDBC_PASSWORD", ""));
            return;
        }
        POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
        POSTGRES.start();
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static final long T = System.currentTimeMillis();
    static final String A = "CGP-P19-ITA-" + T, B = A.replace("ITA", "ITB");
    /** Unique per run, so a leftover row from an earlier run never collides. */
    static final String TAIL = String.format("%04d", T % 10000);
    static final String NUM_A = "+1913555" + TAIL, NUM_B = "+1816555" + TAIL, SHARED = "+18005550000";
    static final String ANN = "+1620555" + TAIL, BOB = "+1785555" + TAIL;

    @Autowired ChurchSmsNumberRepository numbers;
    @Autowired SmsInboxMessageRepository messages;
    @Autowired SmsOptInRepository optIns;
    @Autowired FamilyRepository families;
    @Autowired FamilyMemberRepository members;
    @Autowired NamedParameterJdbcTemplate named;
    @Autowired JdbcTemplate jdbc;
    @Autowired TextInboxService wired;          // proves the Spring wiring; the tests use the stand-in sender below

    SmsService sms = mock(SmsService.class);
    TextInboxService inbox;
    final Map<String, Integer> familyIds = new HashMap<>();

    @BeforeAll
    void seed() {
        when(sms.getFromNumber()).thenReturn(SHARED);
        inbox = new TextInboxService(numbers, messages, optIns, sms, named);
        for (String cid : List.of(A, B)) {
            jdbc.update("insert into church_registration (id, client_id, first_name, last_name, email, church_name, delete_flag, created_date) "
                    + "values (nextval('church_registration_id_seq'), ?, 'T', 'T', ?, ?, false, now())", cid, cid.toLowerCase() + "@x.test", "Church " + cid);
            Family f = new Family(); f.setAppClientId(cid); f = families.save(f); familyIds.put(cid, f.getId());
            FamilyMember m = new FamilyMember(); m.setFamily(f); m.setFirstName("Ann"); m.setLastName(cid.equals(A) ? "Alpha" : "Beta"); m.setRole("Adult");
            m.setPhone("(620) 555-" + TAIL);                                           // the same phone is a member of BOTH churches
            members.save(m);
        }
    }

    @AfterAll
    void cleanUp() {
        for (String cid : List.of(A, B)) {
            jdbc.update("delete from sms_inbox_message where app_client_id = ?", cid);
            jdbc.update("delete from church_sms_number where app_client_id = ?", cid);
            jdbc.update("delete from sms_opt_in where app_client_id = ?", cid);
            jdbc.update("delete from church_registration where client_id = ?", cid);
        }
        for (Integer fid : familyIds.values()) {
            jdbc.update("delete from family_member where family_id = ?", fid);
            jdbc.update("delete from family where id = ?", fid);
        }
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> convs(String cid) { return (List<Map<String, Object>>) inbox.conversations(cid).get("conversations"); }

    @Test @Order(1)
    @DisplayName("before a number is assigned: nothing is kept and there is no inbox")
    void noNumber() {
        assertThat(wired).isNotNull();
        assertThat(inbox.receive(NUM_A, ANN, "Hello?", "SM-" + T + "-0")).isFalse();
        assertThat(inbox.conversations(A)).containsEntry("number", null);
        assertThat(convs(A)).isEmpty();
        assertThat(inbox.unread(A)).isZero();
    }

    @Test @Order(2)
    @DisplayName("numbers: one per church, one church per number, never the shared number")
    void assign() {
        inbox.assign(A, NUM_A, "billed from Jan", "sa");
        inbox.assign(B, NUM_B, null, "sa");
        assertThatThrownBy(() -> inbox.assign(B, NUM_A, null, "sa")).isInstanceOf(InboxException.class).hasMessageContaining("another church");
        assertThatThrownBy(() -> inbox.assign(A, SHARED, null, "sa")).hasMessageContaining("shared");
        assertThatThrownBy(() -> inbox.assign("CGP-NOPE-" + T, "+19135550001", null, "sa")).hasMessageContaining("not found");
        inbox.assign(A, NUM_A, "note changed", "sa");                                   // same church again: updated in place
        assertThat(jdbc.queryForObject("select count(*) from church_sms_number where app_client_id in (?, ?)", Integer.class, A, B)).isEqualTo(2);
        assertThat(inbox.numberOf(A)).isEqualTo(NUM_A);
        assertThat(inbox.assignedNumbers()).extracting(m -> m.get("clientId")).contains(A, B);
    }

    @Test @Order(3)
    @DisplayName("replies land in the church whose number was texted — the same person, two churches, two inboxes")
    void receive() {
        assertThat(inbox.receive(NUM_A, ANN, "Running late on Sunday", "SM-" + T + "-1")).isTrue();
        assertThat(inbox.receive(NUM_A, ANN, "Running late on Sunday", "SM-" + T + "-1")).isFalse();     // delivered twice
        assertThat(inbox.receive(NUM_A, BOB, "Who is this?", "SM-" + T + "-2")).isTrue();
        assertThat(inbox.receive(NUM_B, ANN, "For church B only", "SM-" + T + "-3")).isTrue();
        assertThat(inbox.receive(NUM_A, ANN, "STOP", "SM-" + T + "-4")).isFalse();
        assertThat(inbox.receive(SHARED, ANN, "to the shared number", "SM-" + T + "-5")).isFalse();

        assertThat(convs(A)).hasSize(2);
        Map<String, Object> ann = convs(A).stream().filter(c -> ANN.equals(c.get("phone"))).findFirst().orElseThrow();
        assertThat(ann).containsEntry("name", "Ann Alpha").containsEntry("unread", 1).containsEntry("lastBody", "Running late on Sunday").containsEntry("lastDirection", "IN");
        assertThat(convs(A).stream().filter(c -> BOB.equals(c.get("phone"))).findFirst().orElseThrow()).containsEntry("name", null);
        assertThat(convs(B)).hasSize(1).first().satisfies(c -> assertThat(c).containsEntry("name", "Ann Beta").containsEntry("lastBody", "For church B only"));
        assertThat(inbox.unread(A)).isEqualTo(2);
        assertThat(inbox.unread(B)).isEqualTo(1);
    }

    @Test @Order(4)
    @DisplayName("opening a conversation marks it read for that church only; another church cannot open it")
    @SuppressWarnings("unchecked")
    void thread() {
        Map<String, Object> t = inbox.thread(A, ANN);
        assertThat((List<Map<String, Object>>) t.get("messages")).hasSize(1).first().satisfies(m -> assertThat(m).containsEntry("direction", "IN").containsEntry("body", "Running late on Sunday"));
        assertThat(t).containsEntry("optedOut", false).containsEntry("name", "Ann Alpha");
        assertThat(inbox.unread(A)).isEqualTo(1);
        assertThat(inbox.unread(B)).isEqualTo(1);                                       // church B's copy is untouched
        assertThatThrownBy(() -> inbox.thread(B, BOB)).isInstanceOf(InboxException.class);
    }

    @Test @Order(5)
    @DisplayName("answering: sent for the right church, stored as OUT; not to someone who never texted that church, not after STOP")
    @SuppressWarnings("unchecked")
    void reply() {
        when(sms.sendForClient(eq(A), eq(ANN), anyString())).thenReturn(SendOutcome.ok());
        inbox.reply(A, ANN, "No problem, see you then", "ann");
        verify(sms).sendForClient(A, ANN, "No problem, see you then");
        Map<String, Object> ann = convs(A).stream().filter(c -> ANN.equals(c.get("phone"))).findFirst().orElseThrow();
        assertThat(ann).containsEntry("lastDirection", "OUT").containsEntry("unread", 0);
        assertThat((List<?>) inbox.thread(A, ANN).get("messages")).hasSize(2);

        assertThatThrownBy(() -> inbox.reply(B, BOB, "Hi", "bea")).isInstanceOf(InboxException.class);       // Bob never texted church B
        verify(sms, never()).sendForClient(eq(B), anyString(), anyString());

        com.churchgeniuspro.hibernate.SmsOptIn stop = new com.churchgeniuspro.hibernate.SmsOptIn();
        stop.setAppClientId(A); stop.setFirstName("Bob"); stop.setLastName("Stop"); stop.setPhoneNumber(BOB);
        stop.setConsent(false); stop.setConfirmed(false); stop.setOptedOutAt(LocalDateTime.now());
        optIns.save(stop);
        assertThatThrownBy(() -> inbox.reply(A, BOB, "Hi Bob", "ann")).hasMessageContaining("STOP");
        verify(sms, never()).sendForClient(eq(A), eq(BOB), anyString());
        assertThat(inbox.thread(A, BOB)).containsEntry("optedOut", true).containsEntry("name", "Bob Stop");
    }

    @Test @Order(6)
    @DisplayName("texts older than twelve months are deleted; newer ones stay; removing a number stops new replies")
    void retention() {
        jdbc.update("update sms_inbox_message set created_at = ? where app_client_id = ? and phone_number = ?", LocalDateTime.now().minusMonths(13), A, BOB);
        long before = jdbc.queryForObject("select count(*) from sms_inbox_message where app_client_id = ?", Long.class, A);
        inbox.purge(LocalDateTime.now());
        assertThat(jdbc.queryForObject("select count(*) from sms_inbox_message where app_client_id = ?", Long.class, A)).isEqualTo(before - 1);
        assertThat(jdbc.queryForObject("select count(*) from sms_inbox_message where app_client_id = ?", Long.class, B)).isEqualTo(1);

        Long id = numbers.findByAppClientId(B).orElseThrow().getId();
        inbox.unassign(id);
        assertThat(inbox.receive(NUM_B, ANN, "anyone there?", "SM-" + T + "-9")).isFalse();
        assertThat(inbox.conversations(B)).containsEntry("number", null);
    }
}
