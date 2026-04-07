package com.flashcore.order.config;

import com.flashcore.order.shard.ShardContext;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import liquibase.integration.spring.SpringLiquibase;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

// Liquibase migrations must run against each shard independently.
// The standard LiquibaseAutoConfiguration uses a single DataSource — it
// cannot target multiple databases. We disable it and define three
// SpringLiquibase beans here, each pointing to a specific shard's
// raw HikariCP DataSource (not the routing DataSource).
//
// Why raw HikariCP and not the routing DataSource?
// Because Liquibase runs at startup before any @ShardedByUser annotation
// can be processed — ShardContext is never set during migration. The routing
// DataSource would always use shard 0 (the default). Using a direct connection
// to each shard's URL is the correct approach.
@Slf4j
@Configuration
public class LiquibaseShardConfig {

    @Value("${app.datasource.shard0.url}")    private String shard0Url;
    @Value("${app.datasource.shard0.username}") private String shard0Username;
    @Value("${app.datasource.shard0.password}") private String shard0Password;

    @Value("${app.datasource.shard1.url}")    private String shard1Url;
    @Value("${app.datasource.shard1.username}") private String shard1Username;
    @Value("${app.datasource.shard1.password}") private String shard1Password;

    @Value("${app.datasource.shard2.url}")    private String shard2Url;
    @Value("${app.datasource.shard2.username}") private String shard2Username;
    @Value("${app.datasource.shard2.password}") private String shard2Password;

    private DataSource directDataSource(String url, String user, String pass) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername(user);
        cfg.setPassword(pass);
        cfg.setMaximumPoolSize(2);  // only 2 connections needed for migration
        cfg.setConnectionTimeout(10000);
        return new HikariDataSource(cfg);
    }

    @Bean
    public SpringLiquibase liquibaseShard0() {
        SpringLiquibase lb = new SpringLiquibase();
        lb.setDataSource(directDataSource(shard0Url, shard0Username, shard0Password));
        lb.setChangeLog("classpath:db/changelog/shard0/db.changelog-shard0.yaml");
        lb.setDefaultSchema("public");
        log.info("Running Liquibase migration for shard0");
        return lb;
    }

    @Bean
    public SpringLiquibase liquibaseShard1() {
        SpringLiquibase lb = new SpringLiquibase();
        lb.setDataSource(directDataSource(shard1Url, shard1Username, shard1Password));
        lb.setChangeLog("classpath:db/changelog/shard1/db.changelog-shard1.yaml");
        lb.setDefaultSchema("public");
        log.info("Running Liquibase migration for shard1");
        return lb;
    }

    @Bean
    public SpringLiquibase liquibaseShard2() {
        SpringLiquibase lb = new SpringLiquibase();
        lb.setDataSource(directDataSource(shard2Url, shard2Username, shard2Password));
        lb.setChangeLog("classpath:db/changelog/shard2/db.changelog-shard2.yaml");
        lb.setDefaultSchema("public");
        log.info("Running Liquibase migration for shard2");
        return lb;
    }
}