package io.lingua.workspace.user;

import io.lingua.workspace.auth.UserMapper;
import io.lingua.workspace.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {
    public record Profile(String id, String username, String email, String nickname, String avatarUrl) {}
    public record Avatar(String type, byte[] content) {}

    private final JdbcClient jdbc;
    private final UserMapper mapper;
    private final PasswordEncoder passwords;
    private final String dummyHash;

    AccountService(JdbcClient jdbc, UserMapper mapper, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.passwords = passwords;
        dummyHash = passwords.encode(hash("password timing fallback"));
    }

    @Transactional
    public Profile register(String username, String email, String password) {
        var id = new GeneratedKeyHolder();
        try {
            jdbc.sql("INSERT INTO sys_user(username,email,password_hash,nickname) VALUES (?,?,?,?)")
                    .params(username, email.strip().toLowerCase(Locale.ROOT), passwords.encode(hash(password)), username)
                    .update(id, "id");
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ACCOUNT_EXISTS", "用户名或邮箱已被使用");
        }
        long user = id.getKey().longValue();
        jdbc.sql("INSERT INTO user_preference(user_id,preferences_json,layout_json) VALUES (?,?,JSON_OBJECT())")
                .params(user, "{\"quickSetupPending\":true}").update();
        return profile(user);
    }

    public Profile login(String identifier, String password) {
        var account = mapper.activeAccount(identifier.strip());
        boolean match = passwords.matches(hash(password), account == null ? dummyHash : account.passwordHash());
        if (account == null || !match) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "账户或密码错误");
        }
        return profile(account.id());
    }

    public Profile profile(long user) {
        return jdbc.sql("SELECT id,username,email,nickname,avatar_type FROM sys_user WHERE id=?")
                .param(user).query((rs, number) -> new Profile(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5) == null ? null : "/api/v1/users/me/avatar")).optional()
                .orElseThrow(ApiException::notFound);
    }

    @Transactional
    public Profile update(long user, String nickname, String username) {
        try {
            jdbc.sql("UPDATE sys_user SET nickname=COALESCE(?,nickname), username=COALESCE(?,username) WHERE id=?")
                    .param(nickname == null ? null : nickname.strip()).param(username).param(user).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ACCOUNT_EXISTS", "用户名已被使用");
        }
        return profile(user);
    }

    @Transactional
    public void changePassword(long user, String current, String replacement) {
        var existing = jdbc.sql("SELECT password_hash FROM sys_user WHERE id=? FOR UPDATE")
                .param(user).query(String.class).optional().orElseThrow(ApiException::notFound);
        if (!passwords.matches(hash(current), existing)) {
            throw ApiException.badRequest("CURRENT_PASSWORD_INVALID", "当前密码错误");
        }
        jdbc.sql("UPDATE sys_user SET password_hash=? WHERE id=?")
                .params(passwords.encode(hash(replacement)), user).update();
    }

    public void verifyPassword(long user, String current) {
        var existing = jdbc.sql("SELECT password_hash FROM sys_user WHERE id=?")
                .param(user).query(String.class).optional().orElseThrow(ApiException::notFound);
        if (!passwords.matches(hash(current), existing)) {
            throw ApiException.badRequest("CURRENT_PASSWORD_INVALID", "当前密码错误");
        }
    }

    public Profile changeEmail(long user, String email) {
        try {
            jdbc.sql("UPDATE sys_user SET email=? WHERE id=?").params(email, user).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ACCOUNT_EXISTS", "邮箱已被使用");
        }
        return profile(user);
    }

    public void resetPassword(String email, String password) {
        jdbc.sql("UPDATE sys_user SET password_hash=? WHERE email=? AND status='ACTIVE'")
                .params(passwords.encode(hash(password)), email).update();
    }

    public boolean hasAccount(String email) {
        return jdbc.sql("SELECT COUNT(*) FROM sys_user WHERE email=? AND status='ACTIVE'")
                .param(email).query(Long.class).single() > 0;
    }

    public Profile updateAvatar(long user, String type, byte[] content) {
        jdbc.sql("UPDATE sys_user SET avatar_type=:type, avatar_data=:image WHERE id=:userId")
                .param("type", type).param("image", content).param("userId", user).update();
        return profile(user);
    }

    public Avatar avatar(long user) {
        return jdbc.sql("SELECT avatar_type,avatar_data FROM sys_user WHERE id=? AND avatar_type IS NOT NULL")
                .param(user).query((rs, number) -> new Avatar(rs.getString(1), rs.getBytes(2))).optional()
                .orElseThrow(ApiException::notFound);
    }

    private static String hash(String password) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(password.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
