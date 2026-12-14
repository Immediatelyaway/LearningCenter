package io.lingua.workspace;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Loopback demo only. A host application supplies its own authenticated numeric Principal. */
@RestController
class DemoSecurity {
    @Bean
    InMemoryUserDetailsManager demoUser(@Value("${AGENT_DEMO_PASSWORD}") String password) {
        if (password.length()<16) throw new IllegalArgumentException("Set AGENT_DEMO_PASSWORD (16+ characters)");
        return new InMemoryUserDetailsManager(User.withUsername("1")
                .password("{bcrypt}" + new BCryptPasswordEncoder().encode(password)).roles("USER").build());
    }
    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults()).build();
    }
    @GetMapping("/api/v1/auth/csrf")
    Map<String,String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }
}
