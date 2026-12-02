package com.churchgeniuspro.service;

import com.churchgeniuspro.hibernate.AppUser;
import com.churchgeniuspro.hibernate.SignUp;
import com.churchgeniuspro.hibernate.UserPermissions;
import com.churchgeniuspro.pastor.PastorViewer;
import com.churchgeniuspro.pastor.repository.*;
import com.churchgeniuspro.pastor.service.BibleService;
import com.churchgeniuspro.pastor.service.PastorPlanningService;
import com.churchgeniuspro.pastor.service.SermonLibraryService;
import com.churchgeniuspro.pastor.service.SermonService;
import com.churchgeniuspro.pastor.service.ConceptCatalog;
import com.churchgeniuspro.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pastor's Corner sample data for trial / demo churches: sermons owned by the SuperAdmin login,
 * access granted without losing saved permissions, existing choices respected, idempotent, and
 * never for a regular church.
 */
@DisplayName("Pastor's Corner — trial sample data")
class PastorDemoSeederTest {

    static final AtomicInteger DB = new AtomicInteger();
    static final String TRIAL = "TRIAL-123";

    LocalContainerEntityManagerFactoryBean factory;
    DriverManagerDataSource ds;
    SermonService sermons;
    SermonLibraryService library;
    AppUserRepository users;
    UserPermissionsRepository perms;
    LoginRepository logins;
    PastorDemoSeeder seeder;
    Map<Integer, UserPermissions> saved = new HashMap<>();

    static AppUser user(int id, String role, String privileges) {
        AppUser u = new AppUser();
        u.setId(id); u.setUserId("USR-" + id); u.setRole(role); u.setEnabled(true);
        u.setFirstName("Grace"); u.setLastName("Demo" + id); u.setPrivileges(privileges);
        return u;
    }

    @BeforeEach
    void setUp() {
        ds = new DriverManagerDataSource("jdbc:h2:mem:pastordemo" + DB.incrementAndGet() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(ds);
        factory.setPackagesToScan("com.churchgeniuspro.pastor.entity");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.dialect", "org.hibernate.dialect.H2Dialect"));
        factory.afterPropertiesSet();
        EntityManagerFactory emf = factory.getObject();
        EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(emf);
        JpaRepositoryFactory repos = new JpaRepositoryFactory(em);
        sermons = new SermonService(repos.getRepository(PcSermonRepository.class), repos.getRepository(PcSermonSectionRepository.class),
                repos.getRepository(PcSermonRefRepository.class), repos.getRepository(PcSermonVersionRepository.class),
                repos.getRepository(PcSeriesRepository.class), repos.getRepository(PcTagRepository.class),
                repos.getRepository(PcSermonTagRepository.class), repos.getRepository(PcRecentRepository.class), new JpaTransactionManager(emf));
        NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(ds);
        library = new SermonLibraryService(jdbc, new ConceptCatalog());
        BibleService bible = new BibleService(jdbc);
        MeetingSkipDateRepository skips = mock(MeetingSkipDateRepository.class);
        PastorPlanningService planning = new PastorPlanningService(jdbc, mock(ChurchEventRepository.class), mock(MeetingRepository.class), skips, sermons, bible);

        users = mock(AppUserRepository.class);
        perms = mock(UserPermissionsRepository.class);
        logins = mock(LoginRepository.class);
        when(perms.findByAppUserId(any())).thenAnswer(i -> Optional.ofNullable(saved.get((Integer) i.getArgument(0))));
        when(perms.save(any(UserPermissions.class))).thenAnswer(i -> { UserPermissions p = i.getArgument(0); saved.put(p.getAppUserId(), p); return p; });
        SignUp su = new SignUp(); su.setId(501);
        when(logins.findActiveSignupByUserId("USR-1")).thenReturn(Optional.of(su));
        seeder = new PastorDemoSeeder(users, perms, logins, sermons, planning, bible, jdbc);
    }

    @AfterEach
    void tearDown() { factory.destroy(); }

    @SuppressWarnings("unchecked")
    @Test @DisplayName("a trial church gets 4 sample sermons, a series, favourites and books owned by its SuperAdmin; idempotent")
    void seedsSampleData() {
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(TRIAL)).thenReturn(List.of(user(1, "SuperAdmin", null)));
        assertThat(seeder.wouldFill(TRIAL)).isTrue();
        assertThat(seeder.seed(TRIAL, LocalDate.of(2026, 12, 2))).isEqualTo(4);
        JdbcTemplate j = new JdbcTemplate(ds);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE app_client_id = ? AND owner_login_id = 501", Integer.class, TRIAL)).isEqualTo(4);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE visibility = 'STAFF'", Integer.class)).isEqualTo(3);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE status = 'PREACHED'", Integer.class)).isEqualTo(2);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_series", Integer.class)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_favorite_ref", Integer.class)).isEqualTo(2);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_book", Integer.class)).isEqualTo(2);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon_book", Integer.class)).isEqualTo(2);
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon WHERE prep_deadline IS NOT NULL", Integer.class)).isEqualTo(2);

        PastorViewer owner = new PastorViewer(TRIAL, 501L, "Grace", false, true);
        Map<String, Object> list = library.list(owner, Map.of());
        assertThat(((List<?>) list.get("rows"))).hasSize(4);
        PastorViewer otherStaff = new PastorViewer(TRIAL, 777L, "Other", false, true);
        assertThat(((List<?>) library.list(otherStaff, Map.of("scope", "shared")).get("rows"))).hasSize(3);   // the private draft stays private

        assertThat(seeder.wouldFill(TRIAL)).isFalse();
        assertThat(seeder.seed(TRIAL, LocalDate.of(2026, 12, 2))).isZero();
        assertThat(j.queryForObject("SELECT COUNT(*) FROM pc_sermon", Integer.class)).isEqualTo(4);
    }

    @Test @DisplayName("access: SuperAdmin / Admin get Pastor's Corner, saved permissions kept, explicit choices and other roles untouched")
    void grantsAccess() throws Exception {
        UserPermissions benSaved = new UserPermissions();
        benSaved.setAppUserId(3); benSaved.setPermissions("{\"general\":true,\"general.meetings\":false}");
        saved.put(3, benSaved);
        UserPermissions offSaved = new UserPermissions();
        offSaved.setAppUserId(4); offSaved.setPermissions("{\"pastor\":false}");
        saved.put(4, offSaved);
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc(TRIAL)).thenReturn(List.of(
                user(1, "SuperAdmin", null), user(2, "Admin", null), user(3, "Admin", null), user(4, "SuperAdmin", null), user(5, "User", null)));
        assertThat(seeder.grantAccess(TRIAL)).isEqualTo(3);
        ObjectMapper om = new ObjectMapper();
        Map<?, ?> sa = om.readValue(saved.get(1).getPermissions(), Map.class);
        assertThat(sa.get("pastor")).isEqualTo(true);
        assertThat(sa.get("pastor.ai")).isEqualTo(true);
        Map<?, ?> admin = om.readValue(saved.get(2).getPermissions(), Map.class);
        assertThat(admin.get("pastor")).isEqualTo(true);
        assertThat(admin.size()).isGreaterThan(9);                       // started from the Admin defaults
        Map<?, ?> ben = om.readValue(saved.get(3).getPermissions(), Map.class);
        assertThat(ben.get("general.meetings")).isEqualTo(false);      // saved choice kept
        assertThat(ben.get("pastor.sermons")).isEqualTo(true);
        assertThat(saved.get(4).getPermissions()).isEqualTo("{\"pastor\":false}");   // explicit "off" respected
        assertThat(saved).doesNotContainKey(5);                         // User role not changed
        assertThat(seeder.grantAccess(TRIAL)).isZero();                  // second run: nothing to do
    }

    @Test @DisplayName("never for a regular church; nothing without a SuperAdmin login")
    void guards() {
        assertThatThrownBy(() -> seeder.seed("CHR-1", LocalDate.of(2026, 12, 2))).isInstanceOf(IllegalArgumentException.class);
        assertThat(seeder.wouldFill("CHR-1")).isFalse();
        when(users.findByClientIdAndDeleteFlagFalseOrderByLastNameAscFirstNameAsc("DEMO-9")).thenReturn(List.of(user(2, "Admin", null)));
        assertThat(seeder.wouldFill("DEMO-9")).isFalse();
        assertThat(seeder.seed("DEMO-9", LocalDate.of(2026, 12, 2))).isZero();
    }

    @Test @DisplayName("Service Admin Preview runs without a transaction: no flush, no error, correct answer")
    void previewOutsideTransaction() throws Exception {
        EntityManager failing = mock(EntityManager.class);
        doThrow(new jakarta.persistence.TransactionRequiredException("no transaction")).when(failing).flush();
        var f = PastorDemoSeeder.class.getDeclaredField("em");
        f.setAccessible(true);
        f.set(seeder, failing);
        assertThat(seeder.hasSermons(TRIAL)).isFalse();      // does not throw
        verify(failing, never()).flush();
        assertThat(seeder.wouldFill("CHR-1")).isFalse();     // never for a regular church
    }
}
