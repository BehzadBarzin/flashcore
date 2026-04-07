package com.flashcore.order.config;

import com.flashcore.order.shard.ShardRoutingDataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

@Slf4j
@Configuration
@EnableTransactionManagement
public class ShardDataSourceConfig {

    @Value("${app.datasource.shard0.url}")
    private String shard0Url;
    @Value("${app.datasource.shard0.username}")
    private String shard0Username;
    @Value("${app.datasource.shard0.password}")
    private String shard0Password;

    @Value("${app.datasource.shard1.url}")
    private String shard1Url;
    @Value("${app.datasource.shard1.username}")
    private String shard1Username;
    @Value("${app.datasource.shard1.password}")
    private String shard1Password;

    @Value("${app.datasource.shard2.url}")
    private String shard2Url;
    @Value("${app.datasource.shard2.username}")
    private String shard2Username;
    @Value("${app.datasource.shard2.password}")
    private String shard2Password;

    // Build one HikariCP pool per shard.
    // Each shard has its own independent connection pool — a slow shard
    // does not exhaust connections for healthy shards.
    private HikariDataSource buildHikariDataSource(String url,
                                                   String username,
                                                   String password,
                                                   String poolName) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setPoolName(poolName);
        config.setMaximumPoolSize(10);
        config.setMinimumIdle(3);
        config.setConnectionTimeout(3000);
        config.setLeakDetectionThreshold(60000);
        // lock_timeout: if this connection waits more than 5s for a DB lock,
        // PostgreSQL throws a LockNotAvailableException instead of waiting forever.
        // Requires PostgreSQL 9.0+.
        config.setConnectionInitSql("SET lock_timeout = '5s'");
        return new HikariDataSource(config);
    }

    @Bean
    public DataSource shardDataSource() {
        // Build the target DataSource map: Integer key → HikariCP pool.
        // The keys (0, 1, 2) must match what ShardRoutingDataSource.determineCurrentLookupKey() returns.
        Map<Object, Object> targetDataSources = new HashMap<>();
        targetDataSources.put(0, buildHikariDataSource(shard0Url, shard0Username, shard0Password, "shard0-pool"));
        targetDataSources.put(1, buildHikariDataSource(shard1Url, shard1Username, shard1Password, "shard1-pool"));
        targetDataSources.put(2, buildHikariDataSource(shard2Url, shard2Username, shard2Password, "shard2-pool"));

        ShardRoutingDataSource routingDataSource = new ShardRoutingDataSource();
        routingDataSource.setTargetDataSources(targetDataSources);
        // Default DataSource used when ShardContext is null.
        // This protects scheduled jobs that query across all shards
        // without going through the ShardKeyAspect.
        routingDataSource.setDefaultTargetDataSource(
                buildHikariDataSource(shard0Url, shard0Username, shard0Password, "shard0-default-pool"));
        routingDataSource.afterPropertiesSet();

        // LazyConnectionDataSourceProxy defers the actual DataSource.getConnection()
        // call until the first JDBC statement is executed within the transaction.
        // Without this, Spring's @Transactional interceptor calls getConnection()
        // at the moment the transaction starts — before the ShardKeyAspect
        // has had a chance to call ShardContext.set(). The routing DataSource
        // would then call determineCurrentLookupKey() with a null shard,
        // defaulting every transaction to shard 0.
        return new LazyConnectionDataSourceProxy(routingDataSource);
    }

    @Bean
    @Primary
    public LocalContainerEntityManagerFactoryBean entityManagerFactory() {
        LocalContainerEntityManagerFactoryBean em =
                new LocalContainerEntityManagerFactoryBean();
        em.setDataSource(shardDataSource());
        em.setPackagesToScan("com.flashcore.order.domain");

        HibernateJpaVendorAdapter vendor = new HibernateJpaVendorAdapter();
        vendor.setShowSql(false);
        em.setJpaVendorAdapter(vendor);

        Properties jpaProps = new Properties();
        jpaProps.setProperty("hibernate.dialect",
                "org.hibernate.dialect.PostgreSQLDialect");
        jpaProps.setProperty("hibernate.hbm2ddl.auto", "validate");
        jpaProps.setProperty("hibernate.jdbc.batch_size", "25");
        jpaProps.setProperty("hibernate.order_inserts", "true");
        em.setJpaProperties(jpaProps);

        return em;
    }

    // JpaTransactionManager manages JDBC/JPA transactions for the sharded DataSource.
    // It is named "transactionManager" (default) so @Transactional annotations
    // without an explicit transactionManager attribute use it automatically.
    //
    // IMPORTANT: This is a SEPARATE transaction manager from KafkaTransactionManager.
    // For Kafka+DB atomicity, the KafkaTransactionManager is the primary one
    // (see KafkaProducerConfig), and it is configured to chain-synchronize
    // with this JpaTransactionManager.
    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(
            EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }
}