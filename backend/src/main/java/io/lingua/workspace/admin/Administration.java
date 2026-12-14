package io.lingua.workspace.admin;

import io.lingua.workspace.common.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Administration {
    private final JdbcClient db;
    public Administration(JdbcClient db) { this.db = db; }

    public List<GrantedAuthority> login(long user, boolean console) {
        var access = db.sql("SELECT role,access_epoch FROM sys_user WHERE id=? AND status='ACTIVE'")
                .param(user).query().listOfRows().stream().findFirst().orElseThrow(Administration::denied);
        var epoch = new SimpleGrantedAuthority("EPOCH_" + access.get("access_epoch"));
        if (!console) return List.of(new SimpleGrantedAuthority("ROLE_USER"), epoch);
        if (!"SUPER_ADMIN".equals(access.get("role"))) throw denied();
        audit(user, "LOGIN", user, "管理端登录");
        return List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"), epoch);
    }

    // Check every authenticated request, including sessions created before an account was suspended.
    public boolean allowed(Authentication auth, boolean console) {
        if (auth == null || !auth.isAuthenticated() || !auth.getName().matches("[0-9]+")) return false;
        var roles = auth.getAuthorities();
        if (console && !roles.contains(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))) return false;
        return db.sql("SELECT role,access_epoch FROM sys_user WHERE id=? AND status='ACTIVE'")
                .param(Long.parseLong(auth.getName())).query((rs, row) -> {
                    long epoch = rs.getLong(2);
                    return (!console || "SUPER_ADMIN".equals(rs.getString(1)))
                            && (epoch == 0 || roles.contains(new SimpleGrantedAuthority("EPOCH_" + epoch)));
                }).optional().orElse(false);
    }

    static ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN, "ADMIN_DENIED", "当前账号无管理权限");
    }
    private void audit(long actor, String event, long target, String detail) {
        db.sql("INSERT INTO admin_audit(actor_id,event_type,target_id,detail) VALUES(?,?,?,?)")
                .params(actor,event,target,detail).update();
    }
    private void lockAdmin(long actor) {
        if (!db.sql("SELECT id FROM sys_user WHERE id=? AND role='SUPER_ADMIN' AND status='ACTIVE' FOR UPDATE")
                .param(actor).query(Long.class).optional().isPresent()) throw denied();
    }
    @Transactional
    public void change(long actor, long id, String field, String value, long epoch) {
        if (actor == id) throw ApiException.badRequest("SELF_CHANGE","不能更改自己的角色或状态");
        lockAdmin(actor);
        if (!(field.equals("role") && List.of("SUPER_ADMIN","USER").contains(value)
                || field.equals("status") && List.of("ACTIVE","DISABLED").contains(value))) {
            throw ApiException.badRequest("INVALID_CHANGE","请选择允许的角色或状态");
        }
        var account = db.sql("SELECT role,status FROM sys_user WHERE id=? FOR UPDATE")
                .param(id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        var before = account.get(field);
        if (value.equals(before)) return;
        String sql = field.equals("role")
                ? "UPDATE sys_user SET role=?,access_epoch=access_epoch+1 WHERE id=? AND access_epoch=?"
                : "UPDATE sys_user SET status=?,access_epoch=access_epoch+1 WHERE id=? AND access_epoch=?";
        if (db.sql(sql).params(value,id,epoch).update()!=1)
            throw ApiException.conflict("STALE_ACCOUNT","账号已变更，请刷新后重试");
        audit(actor,field.equals("role")?"ROLE":"STATUS",id,before + " → " + value);
    }
    @Transactional
    public void publish(long actor, String version, String message) {
        lockAdmin(actor);
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql("INSERT INTO version_notice(version,message,published_by) VALUES(?,?,?)")
                .params(version,message.strip(),actor).update(key,"id");
        audit(actor,"PUBLISH",key.getKey().longValue(),version);
    }
    @Transactional
    public void withdraw(long actor, long notice) {
        lockAdmin(actor);
        if (db.sql("UPDATE version_notice SET withdrawn=TRUE WHERE id=? AND withdrawn=FALSE")
                .param(notice).update()!=1) throw ApiException.notFound();
        audit(actor,"WITHDRAW",notice,"撤回公告");
    }
}
