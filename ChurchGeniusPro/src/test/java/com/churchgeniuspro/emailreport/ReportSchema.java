package com.churchgeniuspro.emailreport;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Test support: the application's real tables, created by Hibernate from the entities on an in-memory database. */
final class ReportSchema implements AutoCloseable {

    private static final AtomicInteger DB = new AtomicInteger();
    final DriverManagerDataSource ds;
    final LocalContainerEntityManagerFactoryBean factory;

    ReportSchema() {
        ds = new DriverManagerDataSource("jdbc:h2:mem:emailreport" + DB.incrementAndGet()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(ds);
        factory.setPackagesToScan("com.churchgeniuspro");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        Map<String, Object> props = new HashMap<>();
        props.put("hibernate.hbm2ddl.auto", "create-drop");
        props.put("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
        // The naming rule Spring Boot applies in the application (payDate -> pay_date).
        props.put("hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy");
        factory.setJpaPropertyMap(props);
        factory.afterPropertiesSet();
    }

    @Override public void close() { factory.destroy(); }
}
