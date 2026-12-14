package com.knowledgebase.auth;

import com.knowledgebase.shared.ApiException;
import com.knowledgebase.shared.ApiText;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Accounts implements UserDetailsService, ApplicationRunner {
    private static final int MAX_PASSWORD_FAILURES = 10;
    private static final long PASSWORD_FAILURE_WINDOW = Duration.ofMinutes(1).toNanos();
    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final String bootstrapUsername;
    private final String bootstrapPassword;
    // Sensitive changes take the single account row lock before checking or updating these counters.
    private long passwordFailureStart;
    private int passwordFailures;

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
        return jdbc.sql("""
                SELECT id, username, password_hash, credential_revision FROM app_user WHERE username = :username
                """)
                .param("username", username)
                .query((row, index) -> new AccountPrincipal(UUID.fromString(row.getString("id")),
                        row.getString("username"), row.getString("password_hash"), row.getLong("credential_revision")))
                .optional()
                .orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
    }

    boolean isCurrent(AccountPrincipal principal) {
        return accountQuery("""
                SELECT EXISTS (SELECT 1 FROM app_user WHERE id = :id AND credential_revision = :revision)
                """, principal).query(Boolean.class).single();
    }

    CurrentUser currentUser(AccountPrincipal principal) {
        return accountQuery("""
                SELECT username, display_name, avatar_revision FROM app_user
                WHERE id = :id AND credential_revision = :revision
                """, principal).query((row, index) -> profile(row)).optional().orElseThrow(Accounts::unauthenticated);
    }

    @Transactional
    public ProfileUpdate updateProfile(AccountPrincipal principal, String displayName, String username,
            String currentPassword) {
        String name = ApiText.displayName(displayName);
        String login = username(username);
        LockedAccount account = lock(principal);
        boolean renamed = !login.equals(account.profile().username());
        if (renamed) {
            verifyPassword(account.passwordHash(), currentPassword);
        }
        long revision = principal.revision() + (renamed ? 1 : 0);
        try {
            jdbc.sql("""
                    UPDATE app_user SET username = :username, display_name = :displayName,
                        credential_revision = :revision WHERE id = :id
                    """).param("username", login).param("displayName", name).param("revision", revision)
                    .param("id", principal.id().toString()).update();
        } catch (DuplicateKeyException exception) {
            throw new ApiException(409, "USERNAME_CONFLICT", "该登录账号已被使用。");
        }
        return new ProfileUpdate(new CurrentUser(login, name, account.profile().avatarUrl()),
                renamed ? refreshed(principal.id(), login, revision) : null);
    }

    @Transactional
    public AccountPrincipal updatePassword(AccountPrincipal principal, String currentPassword, String newPassword) {
        requirePassword("newPassword", newPassword);
        LockedAccount account = lock(principal);
        verifyPassword(account.passwordHash(), currentPassword);
        long revision = principal.revision() + 1;
        jdbc.sql("""
                UPDATE app_user SET password_hash = :passwordHash, credential_revision = :revision WHERE id = :id
                """).param("passwordHash", encoder.encode(newPassword)).param("revision", revision)
                .param("id", principal.id().toString()).update();
        return refreshed(principal.id(), account.profile().username(), revision);
    }

    @Transactional
    public CurrentUser updateAvatar(AccountPrincipal principal, Avatar avatar) {
        LockedAccount account = lock(principal);
        String revision = UUID.randomUUID().toString();
        jdbc.sql("""
                UPDATE app_user SET avatar_revision = :revision, avatar_type = :type, avatar_data = :data WHERE id = :id
                """).param("revision", revision).param("type", avatar.mediaType()).param("data", avatar.bytes())
                .param("id", principal.id().toString()).update();
        return new CurrentUser(account.profile().username(), account.profile().displayName(), avatarUrl(revision));
    }

    Avatar avatar(AccountPrincipal principal) {
        return accountQuery("""
                SELECT avatar_type, avatar_data FROM app_user WHERE id = :id AND credential_revision = :revision
                """, principal).query((row, index) -> {
                    String type = row.getString("avatar_type");
                    if (type == null) {
                        throw new ApiException(404, "AVATAR_NOT_FOUND", "当前账号尚未上传头像。");
                    }
                    return new Avatar(type, row.getBytes("avatar_data"));
                }).optional().orElseThrow(Accounts::unauthenticated);
    }

    private LockedAccount lock(AccountPrincipal principal) {
        return accountQuery("""
                SELECT username, display_name, avatar_revision, password_hash FROM app_user
                WHERE id = :id AND credential_revision = :revision FOR UPDATE
                """, principal).query((row, index) -> new LockedAccount(profile(row), row.getString("password_hash")))
                .optional().orElseThrow(Accounts::unauthenticated);
    }

    private JdbcClient.StatementSpec accountQuery(String sql, AccountPrincipal principal) {
        return jdbc.sql(sql).param("id", principal.id().toString()).param("revision", principal.revision());
    }

    private void verifyPassword(String hash, String password) {
        requirePassword("currentPassword", password);
        long now = System.nanoTime();
        if (passwordFailures == 0 || now - passwordFailureStart >= PASSWORD_FAILURE_WINDOW) {
            passwordFailureStart = now;
            passwordFailures = 0;
        }
        if (passwordFailures >= MAX_PASSWORD_FAILURES) {
            throw new ApiException(429, "TOO_MANY_REQUESTS", "密码验证过于频繁，请稍后再试。");
        }
        if (!encoder.matches(password, hash)) {
            passwordFailures++;
            throw new ApiException(400, "CURRENT_PASSWORD_INVALID", "当前密码不正确。");
        }
        passwordFailures = 0;
    }

    private static void requirePassword(String field, String password) {
        if (!validPassword(password)) {
            throw ApiException.invalid(field, "密码不能为空白，且不能超过 72 个 UTF-8 字节。");
        }
    }

    static boolean validPassword(String password) {
        return password != null && password.length() <= 72
                && !password.codePoints().allMatch(ApiText::isWhitespace)
                && StandardCharsets.UTF_8.newEncoder().canEncode(password)
                && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private static String username(String value) {
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw ApiException.invalid("username", "登录账号不能为空或包含控制字符及无效 Unicode 字符。");
        }
        String trimmed = value.trim();
        if (trimmed.isBlank() || trimmed.codePointCount(0, trimmed.length()) > 255) {
            throw ApiException.invalid("username", "登录账号字符数须为 1–255。");
        }
        return trimmed;
    }

    private static AccountPrincipal refreshed(UUID id, String username, long revision) {
        AccountPrincipal principal = new AccountPrincipal(id, username, "", revision);
        principal.eraseCredentials();
        return principal;
    }

    private static CurrentUser profile(ResultSet row) throws SQLException {
        return new CurrentUser(row.getString("username"), row.getString("display_name"),
                avatarUrl(row.getString("avatar_revision")));
    }

    private static String avatarUrl(String revision) {
        return revision == null ? null : "/api/v1/auth/avatar?v=" + revision;
    }

    static ApiException unauthenticated() {
        return new ApiException(401, "UNAUTHENTICATED", "请先登录。");
    }

    public record CurrentUser(String username, String displayName, String avatarUrl) {}
    record ProfileUpdate(CurrentUser profile, AccountPrincipal principal) {}
    private record LockedAccount(CurrentUser profile, String passwordHash) {}
}
