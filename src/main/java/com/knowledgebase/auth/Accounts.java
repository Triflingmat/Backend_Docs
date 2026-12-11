package com.knowledgebase.auth;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Accounts implements UserDetailsService, ApplicationRunner {
    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final String bootstrapUsername;
    private final String bootstrapPassword;

    public Accounts(JdbcClient jdbc, PasswordEncoder encoder,
            @Value("${KB_INITIAL_USERNAME:}") String bootstrapUsername,
            @Value("${KB_INITIAL_PASSWORD:}") String bootstrapPassword) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.bootstrapUsername = bootstrapUsername.trim();
        this.bootstrapPassword = bootstrapPassword;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM app_user)").query(Boolean.class).single()) {
            return;
        }
        if (bootstrapUsername.isBlank() || bootstrapPassword.isBlank()
                || bootstrapUsername.codePoints().anyMatch(Character::isISOControl)
                || bootstrapUsername.codePointCount(0, bootstrapUsername.length()) > 255
                || !StandardCharsets.UTF_8.newEncoder().canEncode(bootstrapUsername)
                || bootstrapPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Set a valid KB_INITIAL_USERNAME (up to 255 characters) and "
                    + "a nonblank KB_INITIAL_PASSWORD (up to 72 UTF-8 bytes)");
        }
        jdbc.sql("""
                INSERT INTO app_user (id, username, password_hash)
                VALUES (:id, :username, :passwordHash)
                ON DUPLICATE KEY UPDATE id = app_user.id
                """)
                .param("id", UUID.randomUUID().toString())
                .param("username", bootstrapUsername)
                .param("passwordHash", encoder.encode(bootstrapPassword))
                .update();
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        if (username.indexOf('\0') >= 0) {
            throw new UsernameNotFoundException("Unknown user");
        }
        return jdbc.sql("SELECT username, password_hash FROM app_user WHERE username = :username")
                .param("username", username)
                .query((row, index) -> User.withUsername(row.getString("username"))
                        .password(row.getString("password_hash")).roles("USER").build())
                .optional()
                .orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
    }
}
