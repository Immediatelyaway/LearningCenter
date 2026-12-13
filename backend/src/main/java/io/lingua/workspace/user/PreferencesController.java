package io.lingua.workspace.user;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/users/me/preferences")
public class PreferencesController {
    record Preferences(String theme, String accentColor, String density, String locale,
                       JsonNode preferences, JsonNode layout, int layoutVersion) {}
    private static final Set<String> THEMES = Set.of("light", "dark", "system");
    private static final Set<String> DENSITIES = Set.of("compact", "standard", "comfortable");
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    PreferencesController(JdbcClient jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    @GetMapping
    Preferences get(Principal principal) { return read(Auth.userId(principal), false); }

    @PatchMapping
    @Transactional
    public Preferences patch(Principal principal, @RequestBody ObjectNode form) {
        long user = Auth.userId(principal);
        var existing = read(user, true);
        String theme = form.path("theme").asText(existing.theme());
        String accent = form.path("accentColor").asText(existing.accentColor());
        String density = form.path("density").asText(existing.density());
        String locale = form.path("locale").asText(existing.locale());
        int version = form.path("layoutVersion").asInt(existing.layoutVersion());
        if (!THEMES.contains(theme) || !DENSITIES.contains(density) || !accent.matches("#[0-9a-fA-F]{6}")
                || !locale.matches("[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8}){0,2}") || version < 1 || version > 100) {
            throw ApiException.badRequest("INVALID_PREFERENCES", "外观或布局设置无效");
        }
        ObjectNode settings = (ObjectNode) existing.preferences().deepCopy();
        if (form.has("preferences")) settings.setAll(requireObject(form.get("preferences")));
        JsonNode layout = form.has("layout") ? requireObject(form.get("layout")) : existing.layout();
        if (settings.toString().length() > 20000 || layout.toString().length() > 20000) {
            throw ApiException.badRequest("INVALID_PREFERENCES", "偏好或布局设置过大");
        }
        jdbc.sql("""
                UPDATE user_preference SET theme=?,accent_color=?,density=?,locale=?,preferences_json=?,
                  layout_json=?,layout_version=? WHERE user_id=?
                """).params(theme, accent, density, locale, settings.toString(), layout.toString(), version, user).update();
        return read(user, false);
    }

    private Preferences read(long user, boolean lock) {
        return jdbc.sql("""
                SELECT theme,accent_color,density,locale,preferences_json,layout_json,layout_version
                FROM user_preference WHERE user_id=?
                """ + (lock ? " FOR UPDATE" : "")).param(user).query((rs, number) ->
                new Preferences(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        decode(rs.getString(5)), decode(rs.getString(6)), rs.getInt(7))).optional()
                .orElseThrow(ApiException::notFound);
    }

    private JsonNode decode(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Stored preferences are invalid"); }
    }

    private ObjectNode requireObject(JsonNode value) {
        if (value instanceof ObjectNode object) return object;
        throw ApiException.badRequest("INVALID_PREFERENCES", "偏好和布局需要 JSON 对象");
    }
}
