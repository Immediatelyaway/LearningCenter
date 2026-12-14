package io.lingua.workspace.admin;

import io.lingua.workspace.common.Auth;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class AdminController {
    private final JdbcClient db;
    private final Administration admin;
    AdminController(JdbcClient db, Administration admin) { this.db = db; this.admin = admin; }
    record Change(@NotBlank String field, @NotBlank String value, @NotNull @PositiveOrZero Long epoch) {}
    record Notice(@NotBlank @Pattern(regexp="[0-9][0-9A-Za-z.+-]{0,31}") String version,
                  @NotBlank @Size(max=1200) String message) {}

    @GetMapping("/admin/accounts")
    Object accounts(Principal actor, @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="0") int page) {
        var users = db.sql("""
            SELECT CAST(id AS CHAR) AS id,username,nickname,email,status,role,access_epoch AS epoch
            FROM sys_user WHERE LOCATE(?,username)>0 OR LOCATE(?,email)>0 OR LOCATE(?,nickname)>0
            ORDER BY id DESC LIMIT 26 OFFSET ?
            """).params(q,q,q,25L * Math.max(0,page)).query().listOfRows();
        return Map.of("actor",actor.getName(),"users",users.subList(0,Math.min(25,users.size())),"more",users.size()>25);
    }
    @PatchMapping("/admin/accounts/{id}")
    void change(Principal p, @PathVariable long id, @Valid @RequestBody Change body) {
        admin.change(Auth.userId(p),id,body.field(),body.value(),body.epoch());
    }
    @GetMapping("/admin/audit")
    Object audit(@RequestParam(defaultValue="0") int page) {
        return db.sql("""
            SELECT a.id,u.username AS actor,a.event_type AS action,a.target_id AS target,a.detail,a.created_at AS created
            FROM admin_audit a LEFT JOIN sys_user u ON u.id=a.actor_id ORDER BY a.id DESC LIMIT 25 OFFSET ?
            """).param(25L * Math.max(0,page)).query().listOfRows();
    }
    @GetMapping("/admin/notices")
    Object notices() {
        return db.sql("SELECT id,version,message,published_at AS created,withdrawn FROM version_notice ORDER BY id DESC LIMIT 50")
                .query().listOfRows();
    }
    @PostMapping("/admin/notices")
    void publish(Principal p, @Valid @RequestBody Notice body) {
        admin.publish(Auth.userId(p),body.version(),body.message());
    }
    @DeleteMapping("/admin/notices/{id}")
    void withdraw(Principal p,@PathVariable long id) { admin.withdraw(Auth.userId(p),id); }

    @GetMapping("/releases/latest")
    Object latest() {
        return db.sql("SELECT version,message FROM version_notice WHERE withdrawn=FALSE ORDER BY id DESC LIMIT 1")
                .query().listOfRows().stream().findFirst().orElse(Map.of());
    }
}
