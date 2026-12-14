package io.lingua.workspace.config;

import io.lingua.workspace.admin.Administration;
import org.springframework.security.authorization.AuthorizationDecision;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiResponse;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    HttpSessionSecurityContextRepository contextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository csrfRepository() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
                                 HttpSessionCsrfTokenRepository csrf, ObjectMapper json, Administration access) throws Exception {
        http.securityContext(context -> context.securityContextRepository(contexts))
            .csrf(config -> config.csrfTokenRepository(csrf))
            .requestCache(cache -> cache.disable())
            .formLogin(login -> login.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable())
            .authorizeHttpRequests(routes -> routes
                    .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                    .requestMatchers("/api/v1/auth/csrf", "/api/v1/auth/login", "/api/v1/auth/register",
                            "/api/v1/auth/admin-login", "/api/v1/auth/apple/nonce", "/api/v1/auth/apple/login",
                            "/api/v1/releases/latest", "/api/v1/auth/capabilities", "/api/v1/auth/password-reset/**",
                            "/actuator/health", "/actuator/health/**", "/swagger-ui/**", "/swagger-ui.html",
                            "/v3/api-docs/**").permitAll()
                    .requestMatchers("/api/v1/auth/logout").authenticated()
                    .requestMatchers("/api/v1/admin/**").access((auth, ctx) -> new AuthorizationDecision(access.allowed(auth.get(), true)))
                    .anyRequest().access((auth, ctx) -> new AuthorizationDecision(access.allowed(auth.get(), false))))
            .exceptionHandling(errors -> errors
                    .authenticationEntryPoint((request, response, ignored) -> {
                        response.setStatus(401);
                        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                        json.writeValue(response.getOutputStream(), ApiResponse.Error.of(request, "AUTH_REQUIRED", "请先登录"));
                    })
                    .accessDeniedHandler((request, response, ignored) -> {
                        response.setStatus(403);
                        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                        json.writeValue(response.getOutputStream(), ApiResponse.Error.of(request, "ACCESS_DENIED", "请求未获授权或安全令牌已过期"));
                    }));
        return http.build();
    }
}
