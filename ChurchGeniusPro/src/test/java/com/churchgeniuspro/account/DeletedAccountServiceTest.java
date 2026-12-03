package com.churchgeniuspro.account;

import com.churchgeniuspro.controller.DeletedAccountAdminController;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.repository.LoginRepository;
import com.churchgeniuspro.service.DeletedAccountService;
import com.churchgeniuspro.service.EmailService;
import com.churchgeniuspro.util.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 2026-12-03 — logins closed by their own user are listed for the Service Admin and can be
 * restored. Real SQL on an in-memory PostgreSQL-mode database; the JPA login repository is a
 * small in-memory stand-in over the same rows.
 */
@DisplayName("Deleted accounts — Service Admin list and restore")
class DeletedAccountServiceTest {

    static final AtomicInteger DB = new AtomicInteger();
    static final String CHURCH = "CHR-A";
    JdbcTemplate jdbc;
    LoginRepository logins;
    Map<Integer, SignUp> rows = new HashMap<>();
    DeletedAccountService svc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:delacct" + DB.incrementAndGet() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE signup (id INT PRIMARY KEY, client_id VARCHAR(255), username VARCHAR(255), deleted BOOLEAN, "
                + "deleted_username VARCHAR(255), deleted_at TIMESTAMP WITH TIME ZONE, deleted_kind VARCHAR(16), deleted_email VARCHAR(255))");
        jdbc.execute("CREATE TABLE app_user (id INT PRIMARY KEY, user_id VARCHAR(255), client_id VARCHAR(255), first_name VARCHAR(255), "
                + "last_name VARCHAR(255), role VARCHAR(50), email VARCHAR(255), enabled BOOLEAN, delete_flag BOOLEAN)");
        jdbc.execute("CREATE TABLE family_member (id INT PRIMARY KEY, member_ref VARCHAR(255), app_client_id VARCHAR(255), first_name VARCHAR(255), "
                + "last_name VARCHAR(255), role VARCHAR(50), email VARCHAR(255), delete_flag BOOLEAN, portal_account_deleted_at TIMESTAMP WITH TIME ZONE)");
        jdbc.execute("CREATE TABLE member_message (id INT PRIMARY KEY, sender_member_id INT, sender_name VARCHAR(120))");
        jdbc.execute("CREATE TABLE service_client (id INT PRIMARY KEY, client_id VARCHAR(255), church_name VARCHAR(255))");
        jdbc.update("INSERT INTO service_client VALUES (1, ?, 'Grace Church')", CHURCH);

        // a member who closed their login
        jdbc.update("INSERT INTO family_member VALUES (7, 'MBR-ann', ?, 'Ann', 'Able', 'Spouse', 'ann@example.org', false, CURRENT_TIMESTAMP)", CHURCH);
        jdbc.update("INSERT INTO member_message VALUES (1, 7, 'Former member'), (2, 7, 'Former member'), (3, 8, 'Bob')");
        closed(42, "MBR-ann#deleted-42", "deleted-42-ab12", "ann", "MEMBER", null);
        // a staff member who closed their login
        jdbc.update("INSERT INTO app_user VALUES (5, 'USR-ruth', ?, 'Ruth', 'Treasurer', 'Admin', 'deleted-5@deleted.invalid', false, true)", CHURCH);
        closed(55, "USR-ruth#deleted-55", "deleted-55-cd34", "ruth", "STAFF", "ruth@example.org");
        // closed before this change (no username kept) and one removed by the church: never listed
        closed(60, "MBR-old#deleted-60", "deleted-60-ee55", null, null, null);

        logins = mock(LoginRepository.class);
        when(logins.findById(anyInt())).thenAnswer(i -> Optional.ofNullable(rows.get((Integer) i.getArgument(0))));
        when(logins.findActiveByUsername(anyString())).thenAnswer(i -> rows.values().stream()
                .filter(s -> !Boolean.TRUE.equals(s.getDeleted()) && s.getUsername().equalsIgnoreCase(i.getArgument(0))).findFirst());
        when(logins.findByClientId(anyString())).thenAnswer(i -> rows.values().stream()
                .filter(s -> !Boolean.TRUE.equals(s.getDeleted()) && i.getArgument(0).equals(s.getClientId())).findFirst());
        when(logins.save(any())).thenAnswer(i -> i.getArgument(0));
        svc = new DeletedAccountService(logins, jdbc, mock(EmailService.class));
    }

    void closed(int id, String clientId, String username, String deletedUsername, String kind, String email) {
        SignUp s = new SignUp();
        s.setId(id); s.setClientId(clientId); s.setUsername(username); s.setPassword(""); s.setDeleted(true); s.setActive(false);
        s.setDeletedUsername(deletedUsername); s.setDeletedKind(kind); s.setDeletedEmail(email);
        s.setDeletedAt(deletedUsername == null ? null : Instant.now());
        rows.put(id, s);
        jdbc.update("INSERT INTO signup VALUES (?, ?, ?, true, ?, CURRENT_TIMESTAMP, ?, ?)", id, clientId, username, deletedUsername, kind, email);
    }

    SignUp live(int id, String clientId, String username) {
        SignUp s = new SignUp(); s.setId(id); s.setClientId(clientId); s.setUsername(username); s.setDeleted(false); s.setActive(true);
        rows.put(id, s);
        return s;
    }

    @Test
    @DisplayName("lists only logins their own user closed after this change, with church, person and type")
    void lists() {
        List<Map<String, Object>> list = svc.list();
        assertThat(list).extracting(m -> m.get("username")).containsExactlyInAnyOrder("ann", "ruth");
        Map<String, Object> ann = list.stream().filter(m -> "ann".equals(m.get("username"))).findFirst().orElseThrow();
        assertThat(ann).containsEntry("kind", "MEMBER").containsEntry("name", "Ann Able").containsEntry("churchName", "Grace Church")
                .containsEntry("churchClientId", CHURCH).containsEntry("recordFound", true).containsEntry("email", "ann@example.org");
        Map<String, Object> ruth = list.stream().filter(m -> "ruth".equals(m.get("username"))).findFirst().orElseThrow();
        assertThat(ruth).containsEntry("kind", "STAFF").containsEntry("role", "Admin").containsEntry("email", "ruth@example.org");
        assertThat(list.toString()).doesNotContain("password");
    }

    @Test
    @DisplayName("restoring a member login: username and reference back, active, unusable password, stamp cleared, chat names back")
    void restoresMember() {
        DeletedAccountService.Outcome o = svc.restore(42, "service-admin:test");
        assertThat(o.ok()).isTrue();
        assertThat(o.message()).contains("Forgot Password").contains("ann");
        SignUp s = rows.get(42);
        assertThat(s.getUsername()).isEqualTo("ann");
        assertThat(s.getClientId()).isEqualTo("MBR-ann");
        assertThat(s.getDeleted()).isFalse();
        assertThat(s.getActive()).isTrue();
        assertThat(s.getDeletedUsername()).isNull();
        assertThat(s.getDeletedAt()).isNull();
        assertThat(s.getDeletedKind()).isNull();
        assertThat(s.getPassword()).as("a hash nobody knows — never blank, never the old password").isNotBlank();
        assertThat(PasswordUtil.matches("", s.getPassword())).isFalse();
        assertThat(s.getCredentialVersion()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT portal_account_deleted_at FROM family_member WHERE id = 7", Object.class)).isNull();
        assertThat(jdbc.queryForList("SELECT sender_name FROM member_message ORDER BY id", String.class))
                .containsExactly("Ann Able", "Ann Able", "Bob");
        assertThat(o.email()).isEqualTo("ann@example.org");
    }

    @Test
    @DisplayName("restoring a staff login: staff record on again with its e-mail")
    void restoresStaff() {
        assertThat(svc.restore(55, "service-admin:test").ok()).isTrue();
        Map<String, Object> u = jdbc.queryForMap("SELECT email, enabled, delete_flag FROM app_user WHERE id = 5");
        assertThat(u).containsEntry("email", "ruth@example.org").containsEntry("enabled", true).containsEntry("delete_flag", false);
        assertThat(rows.get(55).getUsername()).isEqualTo("ruth");
        assertThat(rows.get(55).getClientId()).isEqualTo("USR-ruth");
        assertThat(rows.get(55).getDeletedEmail()).isNull();
    }

    @Test
    @DisplayName("refused with nothing changed: username taken, newer login, record gone, e-mail clash, not a closed account")
    void refusals() {
        // not restorable rows
        assertThat(svc.restore(60, "x").status()).isEqualTo(404);       // closed before this change
        assertThat(svc.restore(999, "x").status()).isEqualTo(404);
        assertThat(svc.restore(null, "x").status()).isEqualTo(404);

        // username taken by someone else meanwhile
        SignUp taker = live(70, "MBR-zed", "ann");
        DeletedAccountService.Outcome o = svc.restore(42, "x");
        assertThat(o.status()).isEqualTo(409);
        assertThat(o.error()).contains("username");
        assertThat(rows.get(42).getDeleted()).isTrue();
        assertThat(jdbc.queryForObject("SELECT portal_account_deleted_at FROM family_member WHERE id = 7", Object.class)).isNotNull();
        rows.remove(70);

        // the same person registered again
        live(71, "MBR-ann", "ann2");
        assertThat(svc.restore(42, "x").status()).isEqualTo(409);
        rows.remove(71);

        // member removed from the church's families
        jdbc.update("UPDATE family_member SET delete_flag = true WHERE id = 7");
        assertThat(svc.restore(42, "x").error()).contains("no longer exists");
        assertThat(svc.list().stream().filter(m -> "ann".equals(m.get("username"))).findFirst().orElseThrow())
                .containsEntry("recordFound", false);

        // another staff login now holds the same e-mail and role in that church
        jdbc.update("INSERT INTO app_user VALUES (6, 'USR-new', ?, 'New', 'Person', 'Admin', 'ruth@example.org', true, false)", CHURCH);
        DeletedAccountService.Outcome clash = svc.restore(55, "x");
        assertThat(clash.status()).isEqualTo(409);
        assertThat(rows.get(55).getDeleted()).isTrue();
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM app_user WHERE id = 5", Boolean.class)).isTrue();

        // a second restore of a restored login is not possible
        jdbc.update("DELETE FROM app_user WHERE id = 6");
        assertThat(svc.restore(55, "x").ok()).isTrue();
        assertThat(svc.restore(55, "x").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("the API is for the Service Admin only")
    void apiGuard() {
        DeletedAccountAdminController c = new DeletedAccountAdminController(svc);
        MockHttpServletRequest none = new MockHttpServletRequest();
        assertThat(c.list(none).getStatusCode().value()).isEqualTo(401);
        assertThat(c.restore(42, none).getStatusCode().value()).isEqualTo(401);

        MockHttpServletRequest church = new MockHttpServletRequest();
        MockHttpSession cs = new MockHttpSession();
        cs.setAttribute("username", "admin"); cs.setAttribute("role", "SuperAdmin"); cs.setAttribute("appClientId", CHURCH);
        church.setSession(cs);
        assertThat(c.list(church).getStatusCode().value()).isEqualTo(401);
        assertThat(c.restore(42, church).getStatusCode().value()).isEqualTo(401);
        assertThat(rows.get(42).getDeleted()).isTrue();

        MockHttpServletRequest admin = new MockHttpServletRequest();
        MockHttpSession as = new MockHttpSession();
        as.setAttribute("serviceAdminId", 1); as.setAttribute("serviceAdminUsername", "root");
        admin.setSession(as);
        assertThat(c.list(admin).getStatusCode().value()).isEqualTo(200);
        assertThat(c.restore(42, admin).getStatusCode().value()).isEqualTo(200);
        assertThat(c.restore(42, admin).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    @DisplayName("pages: final warning before deleting, honest wording, Service Admin card, migration")
    void pagesAndMigration() throws Exception {
        Path st = Path.of("src/main/resources/static");
        String member = Files.readString(st.resolve("memberHome.html"));
        assertThat(member).contains("id=\"deleteAccountWarn\"", "Warning: your account will be deleted", "Yes, delete my account",
                "if (!deleteAccountArmed) {");
        assertThat(member).doesNotContain("permanently delete your member portal login", "cannot be recovered");
        String staff = Files.readString(st.resolve("accountPrivacy.html"));
        assertThat(staff).contains("id=\"apStaffWarn\"", "Warning: your login will be deleted", "Yes, delete my login", "if (!staffArmed) {");
        assertThat(staff).doesNotContain("my login will be deleted and cannot be restored");
        String admin = Files.readString(st.resolve("serviceadminhome.html"));
        assertThat(admin).contains("id=\"deletedAccountsCard\"", "/api/serviceadmin/deleted-accounts", "restoreDeletedAccount(");
        String pub = Files.readString(st.resolve("accountDeletion.html"));
        assertThat(pub).contains("kept on file").doesNotContain("What is deleted");
        String sql = Files.readString(Path.of("scripts/sql/migrate_production.sql"));
        assertThat(sql).contains("ADD COLUMN IF NOT EXISTS deleted_username", "ADD COLUMN IF NOT EXISTS deleted_at",
                "ADD COLUMN IF NOT EXISTS deleted_kind", "ADD COLUMN IF NOT EXISTS deleted_email");
    }
}
