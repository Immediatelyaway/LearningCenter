package io.lingua.workspace;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class WorkspaceApplication {
    public static void main(String[] args) {
        Class<?> entry = Boolean.parseBoolean(System.getenv("LINGUA_ACCOUNTS_ONLY"))
                ? io.lingua.console.AccountsOnly.class : WorkspaceApplication.class;
        SpringApplication.run(entry, args);
    }
}
