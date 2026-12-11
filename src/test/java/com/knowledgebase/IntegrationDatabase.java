package com.knowledgebase;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.MySQLContainer;

final class IntegrationDatabase implements AutoCloseable {
    private final String externalUrl = System.getenv("KB_TEST_DB_URL");
    private final String username = System.getenv().getOrDefault("KB_TEST_DB_USERNAME", "root");
    private final String password = System.getenv().getOrDefault("KB_TEST_DB_PASSWORD", "");
    private String externalDatabase;
    private MySQLContainer<?> mysql;

    void configure(DynamicPropertyRegistry registry) throws SQLException {
        if (externalUrl == null || externalUrl.isBlank()) {
            mysql = new MySQLContainer<>("mysql:8.4")
                    .withUrlParam("sslMode", "DISABLED").withUrlParam("allowPublicKeyRetrieval", "true");
            mysql.start();
            registry.add("spring.datasource.url", mysql::getJdbcUrl);
            registry.add("spring.datasource.username", mysql::getUsername);
            registry.add("spring.datasource.password", mysql::getPassword);
            return;
        }
        int parameters = externalUrl.indexOf('?');
        String address = parameters < 0 ? externalUrl : externalUrl.substring(0, parameters);
        String options = parameters < 0 ? "" : externalUrl.substring(parameters);
        int databaseStart = address.indexOf('/', "jdbc:mysql://".length());
        String host = databaseStart < 0 ? address + "/" : address.substring(0, databaseStart + 1);
        String database = "kb_test_" + UUID.randomUUID().toString().replace("-", "");
        externalSql("CREATE DATABASE " + database + " CHARACTER SET utf8mb4");
        externalDatabase = database;
        registry.add("spring.datasource.url", () -> host + database + options);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
    }

    @Override
    public void close() throws SQLException {
        if (externalDatabase != null) {
            externalSql("DROP DATABASE " + externalDatabase);
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    private void externalSql(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(externalUrl, username, password);
             var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }
}
