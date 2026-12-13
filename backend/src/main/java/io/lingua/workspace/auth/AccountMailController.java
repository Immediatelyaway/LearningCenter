package io.lingua.workspace.auth;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import io.lingua.workspace.user.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class AccountMailController {
    record ResetRequest(@Email @NotBlank @Size(max=254) String email) {}
    record ResetConfirmation(@Pattern(regexp="[A-Za-z0-9_-]{32}") @NotBlank String token,
                             @NotBlank @Size(min=8,max=256) String password) {}
    record EmailRequest(@Email @NotBlank @Size(max=254) String email,
                        @NotBlank @Size(max=256) String currentPassword) {}
    record EmailConfirmation(@Pattern(regexp="[A-Za-z0-9_-]{32}") @NotBlank String token) {}
    private final SecureRandom random = new SecureRandom();
    private final AccountService accounts;
    private final StringRedisTemplate redis;
    private final ObjectProvider<JavaMailSender> mailer;
    private final String sender;

    AccountMailController(AccountService accounts, StringRedisTemplate redis, ObjectProvider<JavaMailSender> mailer,
                          @Value("${ACCOUNT_MAIL_FROM:}") String sender) {
        this.accounts = accounts;
        this.redis = redis;
        this.mailer = mailer;
        this.sender = sender;
    }

    @GetMapping("/auth/capabilities")
    Map<String, Boolean> capabilities() {
        return Map.of("accountEmail", !sender.isBlank() && mailer.getIfAvailable() != null);
    }

    @PostMapping("/auth/password-reset/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void requestReset(@Valid @RequestBody ResetRequest form) {
        requireMailer();
        String email = normalize(form.email());
        if (rateAllows("reset", email) && accounts.hasAccount(email)) {
            send("reset", email, email, "英语学习工作空间 · 密码重置");
        }
    }

    @PostMapping("/auth/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirmReset(@Valid @RequestBody ResetConfirmation form) {
        requireMailer();
        accounts.resetPassword(consume("reset", form.token()), form.password());
    }

    @PostMapping("/users/me/email/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void requestEmail(Principal principal, @Valid @RequestBody EmailRequest form) {
        requireMailer();
        long user = Auth.userId(principal);
        String email = normalize(form.email());
        if (!rateAllows("email", Long.toString(user))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "ACCOUNT_MAIL_LIMIT", "发送过于频繁，请稍后重试");
        }
        accounts.verifyPassword(user, form.currentPassword());
        send("address:" + user, email, email, "英语学习工作空间 · 验证新邮箱");
    }

    @PostMapping("/users/me/email/confirm")
    AccountService.Profile confirmEmail(Principal principal, @Valid @RequestBody EmailConfirmation form) {
        requireMailer();
        long user = Auth.userId(principal);
        return accounts.changeEmail(user, consume("address:" + user, form.token()));
    }

    private boolean rateAllows(String type, String value) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("lingua:mail:limit:" + type + ":" + digest(value),
                "1", Duration.ofSeconds(60)));
    }

    private void send(String action, String email, String destination, String subject) {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String key = tokenKey(action, token);
        redis.opsForValue().set(key, destination, Duration.ofMinutes(15));
        var message = new SimpleMailMessage();
        message.setFrom(sender);
        message.setTo(email);
        message.setSubject(subject);
        message.setText("请在英语学习工作空间输入以下验证码。有效期 15 分钟，仅可使用一次。\n\n" + token);
        try {
            requireMailer().send(message);
        } catch (MailException e) {
            redis.delete(key);
            if (!action.equals("reset")) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_MAIL_FAILED", "暂时无法发送邮件");
            }
        }
    }

    private String consume(String action, String token) {
        String value = redis.opsForValue().getAndDelete(tokenKey(action, token));
        if (value == null) throw ApiException.badRequest("INVALID_ACCOUNT_TOKEN", "验证码无效或已过期");
        return value;
    }

    private JavaMailSender requireMailer() {
        var mail = mailer.getIfAvailable();
        if (mail == null || sender.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_MAIL_DISABLED", "部署尚未配置邮件服务");
        }
        return mail;
    }

    private static String normalize(String email) { return email.strip().toLowerCase(Locale.ROOT); }

    private static String tokenKey(String action, String token) { return "lingua:mail:" + action + ":" + digest(token); }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
