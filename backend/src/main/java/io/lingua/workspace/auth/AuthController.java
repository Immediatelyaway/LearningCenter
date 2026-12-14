package io.lingua.workspace.auth;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.user.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import io.lingua.workspace.admin.Administration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    record Registration(@NotBlank @Pattern(regexp = "[\\p{L}\\p{N}_.-]{3,40}") String username,
                        @NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(min = 8, max = 256) String password) {}
    record Login(@NotBlank @Size(max = 254) String identifier, @NotBlank @Size(max = 256) String password) {}
    private static final DefaultRedisScript<Long> RATE_LIMIT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);

    private final AccountService accounts;
    private final Administration administration;
    private final AppleIdentity apple;
    private final StringRedisTemplate redis;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrf;

    AuthController(AccountService accounts, StringRedisTemplate redis,
                   HttpSessionSecurityContextRepository contexts, HttpSessionCsrfTokenRepository csrf, Administration administration, AppleIdentity apple) {
        this.administration = administration;
        this.apple = apple;
        this.accounts = accounts;
        this.redis = redis;
        this.contexts = contexts;
        this.csrf = csrf;
    }

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    AccountService.Profile register(@Valid @RequestBody Registration form, HttpServletRequest request,
                                    HttpServletResponse response) {
        limit("register", request, 12);
        var profile = accounts.register(form.username(), form.email(), form.password());
        authenticate(profile.id(), request, response, false);
        return profile;
    }

    @PostMapping("/login")
    AccountService.Profile login(@Valid @RequestBody Login form, HttpServletRequest request,
                                 HttpServletResponse response) {
        limit("login", request, 30);
        var profile = accounts.login(form.identifier(), form.password());
        authenticate(profile.id(), request, response, false);
        return profile;
    }

    @PostMapping("/admin-login")
    AccountService.Profile console(@Valid @RequestBody Login form, HttpServletRequest request, HttpServletResponse response) {
        limit("login", request, 30);
        var profile = accounts.login(form.identifier(), form.password());
        authenticate(profile.id(), request, response, true);
        return profile;
    }

    @PostMapping("/apple/nonce")
    Map<String,String> nonce(HttpServletRequest request) {
        limit("apple-nonce", request, 30);
        return Map.of("nonce", apple.challenge());
    }

    @PostMapping("/apple/login")
    AccountService.Profile appleLogin(@Valid @RequestBody AppleIdentity.Login form, HttpServletRequest request, HttpServletResponse response) {
        limit("apple-login", request, 30);
        var profile = apple.login(form);
        authenticate(profile.id(),request,response,false);
        return profile;
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        csrf.saveToken(null, request, response);
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String userId, HttpServletRequest request, HttpServletResponse response, boolean console) {
        var grants = administration.login(Long.parseLong(userId), console);
        request.getSession();
        request.changeSessionId();
        csrf.saveToken(null, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                userId, null, grants));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
    }

    private void limit(String action, HttpServletRequest request, int max) {
        String key = "lingua:rate:" + action + ":" + request.getRemoteAddr();
        Long count = redis.execute(RATE_LIMIT, List.of(key), String.valueOf(Duration.ofMinutes(5).toSeconds()));
        if (count != null && count > max) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AUTH_RATE_LIMIT", "请求过多，请稍后再试");
        }
    }
}
