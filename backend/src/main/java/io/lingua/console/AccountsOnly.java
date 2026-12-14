package io.lingua.console;

import io.lingua.workspace.auth.UserMapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/** Separate application graph: no task scheduler, media storage, inference or learning controllers. */
@Configuration
@EnableAutoConfiguration(exclude = UserDetailsServiceAutoConfiguration.class)
@MapperScan(basePackageClasses = UserMapper.class)
@ComponentScan({"io.lingua.workspace.common","io.lingua.workspace.auth","io.lingua.workspace.config",
        "io.lingua.workspace.admin","io.lingua.workspace.user"})
public class AccountsOnly {}
