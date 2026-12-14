package io.lingua.workspace.admin;

import io.lingua.workspace.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class AdministrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }
    @Autowired Administration admin;
    @Autowired JdbcClient db;
    @Test void sessionRevocationAndSeparation() {
        db.sql("""
          INSERT INTO sys_user(id,username,email,nickname,password_hash,role) VALUES
          (1,'owner','owner@example.org','Owner','x','SUPER_ADMIN'),(2,'test','test@example.org','Test','x','USER')
          """).update();
        var user = UsernamePasswordAuthenticationToken.authenticated("2",null,admin.login(2,false));
        var owner = UsernamePasswordAuthenticationToken.authenticated("1",null,admin.login(1,true));
        assertThat(admin.allowed(owner,true)).isTrue();
        assertThat(admin.allowed(user,true)).isFalse();
        assertThatThrownBy(()->admin.login(2,true)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->admin.change(1,1,"role","USER",0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->admin.change(2,1,"status","DISABLED",0)).isInstanceOf(ApiException.class);
        admin.change(1,2,"status","DISABLED",0);
        assertThat(admin.allowed(user,false)).isFalse();
        assertThatThrownBy(()->admin.change(1,2,"status","ACTIVE",0)).isInstanceOf(ApiException.class);
        admin.change(1,2,"status","ACTIVE",1);
        assertThat(admin.allowed(user,false)).isFalse();
        admin.change(1,2,"role","SUPER_ADMIN",2);
        var elevated = UsernamePasswordAuthenticationToken.authenticated("2",null,admin.login(2,true));
        assertThat(admin.allowed(elevated,true)).isTrue();
        admin.change(1,2,"role","USER",3);
        assertThat(admin.allowed(elevated,true)).isFalse();
        admin.publish(1,"1.1","test");
        admin.withdraw(1,1);
        assertThat(db.sql("SELECT COUNT(*) FROM admin_audit").query(Integer.class).single()).isEqualTo(8);
    }
}
