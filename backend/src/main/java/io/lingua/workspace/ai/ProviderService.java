package io.lingua.workspace.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.ApiResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProviderService {
    record Provider(String id, String name, String providerType, String apiProtocol, String baseUrl,
                    String keyMask, boolean hasApiKey, boolean enabled, int timeoutMs, int maxRetries,
                    JsonNode extraConfig, long revision) {}
    record Model(String id, String modelIdentifier, String displayName, JsonNode capabilities, boolean enabled) {}
    record Connection(String baseUrl, String key, int timeoutMs, int maxRetries) {}
    record ProviderRow(Provider view, byte[] secret, int keyVersion) {}
    record ModelSnapshot(String id, String modelIdentifier, String providerId, String protocol, String baseUrl,
                         long configVersion, int keyVersion, String providerName) {}

    private static final Set<String> PROTOCOLS = Set.of("OPENAI_COMPATIBLE", "ANTHROPIC_MESSAGES", LibreTranslateClient.PROTOCOL);
    private static final Set<String> CAPABILITIES = Set.of("TEXT", "TRANSLATION", "ASR", "VISION", "TTS");
    private static final Map<String, Set<String>> PURPOSES = Map.of(
            "TRANSLATION", Set.of("TEXT", "TRANSLATION"), "ASR", Set.of("ASR"),
            "TTS", Set.of("TTS"), "ASSISTANT", Set.of("TEXT"), "AGENT", Set.of("TEXT", "VISION"));

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final CredentialCipher keys;
    private final ProviderAddress addresses;
    private final OpenAiClient remote;
    private final LibreTranslateClient libre;

    ProviderService(JdbcClient jdbc, ObjectMapper json, CredentialCipher keys, ProviderAddress addresses, OpenAiClient remote, LibreTranslateClient libre) {
        this.jdbc = jdbc;
        this.json = json;
        this.keys = keys;
        this.addresses = addresses;
        this.remote = remote;
        this.libre = libre;
    }

    List<Provider> list(long user) {
        return jdbc.sql("SELECT * FROM ai_provider WHERE user_id=? ORDER BY name,id").param(user)
                .query((rs, n) -> providerRow(rs).view()).list();
    }

    Provider get(long user, long provider) { return row(user, provider, false).view(); }

    @Transactional
    public Provider save(long user, Long provider, JsonNode payload) {
        ProviderRow previous = provider == null ? null : row(user, provider, true);
        Provider values = previous == null ? null : previous.view();
        String name = str(payload, "name", values == null ? "" : values.name(), 120);
        String preset = str(payload, "providerType", values == null ? "CUSTOM" : values.providerType(), 40);
        String protocol = str(payload, "apiProtocol", values == null ? "OPENAI_COMPATIBLE" : values.apiProtocol(), 40);
        String base = str(payload, "baseUrl", values == null ? "" : values.baseUrl(), 600);
        String secret = str(payload, "apiKey", "", 2000);
        byte[] encrypted = previous == null ? null : previous.secret();
        int keyVersion = previous == null ? 0 : previous.keyVersion();
        boolean enabled = payload.path("enabled").asBoolean(values == null || values.enabled());
        int timeout = payload.path("timeoutMs").asInt(values == null ? 10000 : values.timeoutMs());
        int retries = payload.path("maxRetries").asInt(values == null ? 2 : values.maxRetries());
        JsonNode extra = payload.has("extraConfig") ? payload.get("extraConfig") :
                values == null ? json.createObjectNode() : values.extraConfig();
        boolean clear = payload.path("clearApiKey").asBoolean();
        if (name.isBlank() || preset.isBlank() || !PROTOCOLS.contains(protocol) || timeout < 1000
                || timeout > 60000 || retries < 0 || retries > 2 || !extra.isObject() || !extra.isEmpty()
                || (clear && !secret.isEmpty()) || secret.chars().anyMatch(ch -> ch < 33 || ch > 126)) {
            throw ApiException.badRequest("INVALID_PROVIDER", "请检查供应商名称、协议、超时及密钥设置");
        }
        String baseUrl = addresses.parse(base).toString();
        if (clear) {
            encrypted = null;
            keyVersion++;
        } else if (!secret.isEmpty()) {
            encrypted = keys.encrypt(user, secret);
            keyVersion++;
        }
        try {
            if (provider == null) {
                var key = new GeneratedKeyHolder();
                jdbc.sql("""
                        INSERT INTO ai_provider(user_id,name,provider_type,api_protocol,base_url,encrypted_key,
                          key_version,enabled,timeout_ms,max_retries,extra_config_json)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?)
                        """).param(user).param(name).param(preset).param(protocol).param(baseUrl).param(encrypted)
                        .param(keyVersion).param(enabled).param(timeout).param(retries).param(extra.toString()).update(key, "id");
                provider = key.getKey().longValue();
            } else {
                jdbc.sql("""
                        UPDATE ai_provider SET name=?,provider_type=?,api_protocol=?,base_url=?,encrypted_key=?,
                          key_version=?,enabled=?,timeout_ms=?,max_retries=?,extra_config_json=?,revision=revision+1
                        WHERE user_id=? AND id=?
                        """).param(name).param(preset).param(protocol).param(baseUrl).param(encrypted)
                        .param(keyVersion).param(enabled).param(timeout).param(retries).param(extra.toString())
                        .param(user).param(provider).update();
                if (!enabled) {
                    jdbc.sql("""
                            DELETE b FROM ai_model_binding b JOIN ai_model m ON m.id=b.model_id
                            WHERE b.user_id=? AND m.provider_id=?
                            """).params(user, provider).update();
                }
            }
            if (LibreTranslateClient.PROTOCOL.equals(protocol)) {
                jdbc.sql("""
                        INSERT INTO ai_model(provider_id,model_identifier,display_name,capabilities_json,enabled)
                        VALUES (?, ?, 'LibreTranslate', JSON_ARRAY('TRANSLATION'), TRUE)
                        ON DUPLICATE KEY UPDATE capabilities_json=JSON_ARRAY('TRANSLATION'),enabled=TRUE
                        """).params(provider, LibreTranslateClient.MODEL_ID).update();
                jdbc.sql("""
                        DELETE b FROM ai_model_binding b JOIN ai_model m ON m.id=b.model_id
                        WHERE b.user_id=? AND m.provider_id=?
                          AND (b.purpose<>'TRANSLATION' OR m.model_identifier<>?)
                        """).params(user, provider, LibreTranslateClient.MODEL_ID).update();
            } else if (values != null && LibreTranslateClient.PROTOCOL.equals(values.apiProtocol())) {
                jdbc.sql("DELETE FROM ai_model WHERE provider_id=? AND model_identifier=?")
                        .params(provider, LibreTranslateClient.MODEL_ID).update();
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PROVIDER_EXISTS", "已存在同名供应商");
        }
        return get(user, provider);
    }

    void delete(long user, long provider) {
        if (jdbc.sql("DELETE FROM ai_provider WHERE user_id=? AND id=?").params(user, provider).update() != 1) {
            throw ApiException.notFound();
        }
    }

    List<Model> models(long user, long provider) {
        var settings = get(user, provider);
        if (LibreTranslateClient.PROTOCOL.equals(settings.apiProtocol())) {
            return jdbc.sql("SELECT * FROM ai_model WHERE provider_id=? AND model_identifier=?")
                    .params(provider, LibreTranslateClient.MODEL_ID).query((rs, n) -> modelRow(rs)).list();
        }
        return jdbc.sql("SELECT * FROM ai_model WHERE provider_id=? ORDER BY model_identifier")
                .param(provider).query((rs, n) -> modelRow(rs)).list();
    }

    @Transactional
    public Model saveModel(long user, Long provider, Long model, JsonNode payload) {
        Model previous = model == null ? null : model(user, model);
        if (provider != null) requireEditableModelProtocol(get(user, provider).apiProtocol());
        else requireEditableModel(user, model);
        String identifier = str(payload, "modelIdentifier", previous == null ? "" : previous.modelIdentifier(), 200);
        String name = str(payload, "displayName", previous == null ? identifier : previous.displayName(), 200);
        JsonNode capabilities = payload.has("capabilities") ? payload.get("capabilities") :
                previous == null ? json.createArrayNode().add("TEXT") : previous.capabilities();
        boolean enabled = payload.path("enabled").asBoolean(previous == null || previous.enabled());
        if (identifier.isBlank() || name.isBlank() || !capabilities.isArray() || capabilities.isEmpty()
                || capabilities.size() > CAPABILITIES.size()) {
            throw ApiException.badRequest("INVALID_MODEL", "请填写模型 ID 并选择能力");
        }
        for (JsonNode capability : capabilities) {
            if (!CAPABILITIES.contains(capability.asText())) throw ApiException.badRequest("INVALID_MODEL", "模型能力无效");
        }
        try {
            if (model == null) {
                var key = new GeneratedKeyHolder();
                jdbc.sql("""
                        INSERT INTO ai_model(provider_id,model_identifier,display_name,capabilities_json,enabled)
                        VALUES (?,?,?,?,?)
                        """).params(provider, identifier, name, capabilities.toString(), enabled).update(key, "id");
                model = key.getKey().longValue();
            } else {
                jdbc.sql("""
                        UPDATE ai_model SET model_identifier=?,display_name=?,capabilities_json=?,enabled=? WHERE id=?
                        """).params(identifier, name, capabilities.toString(), enabled, model).update();
                for (var purpose : PURPOSES.entrySet()) {
                    boolean valid = supportsPurpose(capabilities, purpose.getKey());
                    if (!enabled || !valid) {
                        jdbc.sql("DELETE FROM ai_model_binding WHERE user_id=? AND model_id=? AND purpose=?")
                                .params(user, model, purpose.getKey()).update();
                    }
                }
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("MODEL_EXISTS", "该供应商已配置这个模型 ID");
        }
        return model(user, model);
    }

    void deleteModel(long user, long model) {
        requireEditableModel(user, model);
        int count = jdbc.sql("""
                DELETE m FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id WHERE p.user_id=? AND m.id=?
                """).params(user, model).update();
        if (count != 1) throw ApiException.notFound();
    }

    private void requireEditableModel(long user, long model) {
        String protocol = jdbc.sql("""
                SELECT p.api_protocol FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE p.user_id=? AND m.id=?
                """).params(user, model).query(String.class).optional().orElseThrow(ApiException::notFound);
        requireEditableModelProtocol(protocol);
    }

    private void requireEditableModelProtocol(String protocol) {
        if (LibreTranslateClient.PROTOCOL.equals(protocol)) {
            throw ApiException.badRequest("TRANSLATION_MODEL_MANAGED", "LibreTranslate 由翻译服务直接提供，无需另外配置模型");
        }
    }

    boolean hasAsrModel(long user) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE p.user_id=? AND p.enabled AND m.enabled AND p.api_protocol='OPENAI_COMPATIBLE'
                AND JSON_CONTAINS(m.capabilities_json, JSON_QUOTE('ASR')))
                """).param(user).query(Boolean.class).single();
    }

    boolean hasAgentModel(long user) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE p.user_id=? AND p.enabled AND m.enabled AND p.api_protocol='OPENAI_COMPATIBLE'
                AND JSON_CONTAINS(m.capabilities_json, JSON_ARRAY('TEXT', 'VISION')))
                """).param(user).query(Boolean.class).single();
    }

    String localOllamaUrl() {
        return addresses.localOllamaUrl();
    }

    private static boolean supportsPurpose(JsonNode capabilities, String purpose) {
        // A per-request selection, deliberately absent from the set of persistent model bindings.
        if ("DOCUMENT_VISION".equals(purpose)) {
            for (var capability : capabilities) if ("VISION".equals(capability.asText())) return true;
            return false;
        }
        var accepted = PURPOSES.get(purpose);
        if (accepted == null) return false;
        var actual = new java.util.HashSet<String>();
        capabilities.forEach(item -> actual.add(item.asText()));
        return "AGENT".equals(purpose) ? actual.containsAll(accepted) : actual.stream().anyMatch(accepted::contains);
    }

    Map<String, String> bindings(long user) {
        var bindings = new LinkedHashMap<String, String>();
        jdbc.sql("SELECT purpose,model_id FROM ai_model_binding WHERE user_id=? ORDER BY purpose")
                .param(user).query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list()
                .forEach(entry -> bindings.put(entry.getKey(), entry.getValue()));
        return bindings;
    }

    @Transactional
    public Map<String, String> bind(long user, Map<String, String> requested) {
        jdbc.sql("SELECT id FROM sys_user WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        jdbc.sql("DELETE FROM ai_model_binding WHERE user_id=?").param(user).update();
        requested.forEach((purpose, id) -> {
            if (!PURPOSES.containsKey(purpose)) throw ApiException.badRequest("INVALID_BINDING", "未知用途");
            if (id == null || id.isBlank()) return;
            long modelId = numericId(id);
            snapshot(user, modelId, purpose);
            jdbc.sql("INSERT INTO ai_model_binding(user_id,purpose,model_id) VALUES (?,?,?)")
                    .params(user, purpose, modelId).update();
        });
        return bindings(user);
    }

    ModelSnapshot snapshot(long user, long model, String purpose) {
        return jdbc.sql("""
                SELECT m.id,m.model_identifier,m.capabilities_json,m.enabled,p.id,p.api_protocol,p.base_url,p.revision,
                       p.key_version,p.enabled,p.name FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id
                WHERE p.user_id=? AND m.id=? FOR UPDATE
                """).params(user, model).query((rs, n) -> {
                    String protocol = rs.getString(6);
                    boolean compatible = supportsPurpose(decode(rs.getString(3)), purpose)
                            && (!"AGENT".equals(purpose) || supportsSubtitleProtocol(protocol, purpose));
                    boolean libreMatch = !LibreTranslateClient.PROTOCOL.equals(protocol)
                            || ("TRANSLATION".equals(purpose) && LibreTranslateClient.MODEL_ID.equals(rs.getString(2)));
                    if (!compatible || !libreMatch || !rs.getBoolean(4) || !rs.getBoolean(10)) {
                        throw ApiException.badRequest("INVALID_BINDING", "模型未启用或缺少此用途所需的能力");
                    }
                    return new ModelSnapshot(rs.getString(1), rs.getString(2), rs.getString(5), rs.getString(6),
                            rs.getString(7), rs.getLong(8), rs.getInt(9), rs.getString(11));
                }).optional().orElseThrow(ApiException::notFound);
    }

    ApiResponse.Page<Map<String, String>> discover(long user, long provider) {
        JsonNode discovered = remote.models(openAiConnection(user, provider));
        if (!discovered.isArray()) throw ApiException.badRequest("AI_RESPONSE_INVALID", "供应商没有返回模型列表");
        var items = new java.util.ArrayList<Map<String, String>>();
        for (JsonNode item : discovered) {
            String id = item.path("id").asText();
            if (!id.isBlank() && id.length() <= 200) items.add(Map.of("modelIdentifier", id, "displayName", id));
        }
        return new ApiResponse.Page<>(items, items.size());
    }

    Map<String, String> test(long user, long provider, String modelId, String purpose) {
        var credentials = row(user, provider, false);
        var config = connection(user, credentials);
        if (LibreTranslateClient.PROTOCOL.equals(credentials.view().apiProtocol())) {
            libre.verifyLanguages(config);
            return Map.of("status", "OK", "message", "LibreTranslate 连接和语言列表读取成功");
        }
        if (!"OPENAI_COMPATIBLE".equals(credentials.view().apiProtocol())) throw protocolUnavailable();
        if (modelId == null || modelId.isBlank()) {
            if (!remote.models(config).isArray()) {
                throw ApiException.badRequest("AI_RESPONSE_INVALID", "供应商没有返回模型列表");
            }
            return Map.of("status", "OK", "message", "连接和模型列表读取成功");
        }
        long modelNumber = numericId(modelId);
        var model = model(user, modelNumber);
        boolean linked = jdbc.sql("SELECT COUNT(*) FROM ai_model WHERE provider_id=? AND id=? AND enabled=TRUE")
                .params(provider, modelNumber).query(Long.class).single() == 1;
        if (!linked) throw ApiException.notFound();
        var usage = new OpenAiClient.UsageContext(user, null, provider, credentials.view().name(), "CONNECTION_TEST");
        if ("AGENT".equals(purpose)) {
            if (!supportsPurpose(model.capabilities(), "AGENT")) {
                throw ApiException.badRequest("INVALID_MODEL_CAPABILITY", "基座模型须支持文本和视觉输入");
            }
            remote.testVision(config, model.modelIdentifier(), usage);
            return Map.of("status", "OK", "message", "基座模型已通过图片与结构化输出短测", "modelIdentifier", model.modelIdentifier());
        }
        String capability = "ASR".equals(purpose) ? "ASR" : "TEXT";
        boolean supported = false;
        for (var value : model.capabilities()) {
            supported |= capability.equals(value.asText()) || "TEXT".equals(capability) && "TRANSLATION".equals(value.asText());
        }
        if (!supported) {
            throw ApiException.badRequest("INVALID_MODEL_CAPABILITY", "模型没有测试所需的能力");
        }
        if ("ASR".equals(capability)) {
            remote.testTranscription(config, model.modelIdentifier(), usage);
            return Map.of("status", "OK", "message", "语音模型已通过带时间戳接口测试", "modelIdentifier", model.modelIdentifier());
        }
        remote.text(config, model.modelIdentifier(), "Reply with only OK.", usage, null);
        return Map.of("status", "OK", "message", "模型文本调用成功", "modelIdentifier", model.modelIdentifier());
    }

    Connection checkedConnection(long user, ModelSnapshot model, String purpose) {
        var snapshot = json.createObjectNode().put("id",model.id()).put("providerId",model.providerId())
                .put("modelIdentifier",model.modelIdentifier()).put("apiProtocol",model.protocol())
                .put("providerRevision",model.configVersion()).put("keyVersion",model.keyVersion());
        return subtitleConnection(user,snapshot,purpose);
    }

    Connection subtitleConnection(long user, JsonNode snapshot, String purpose) {
        long modelId = numericId(snapshot.path("id").asText());
        var model = model(user, modelId);
        long providerId = numericId(snapshot.path("providerId").asText());
        var credentials = row(user, providerId, false);
        var provider = credentials.view();
        boolean linked = jdbc.sql("SELECT COUNT(*) FROM ai_model WHERE id=? AND provider_id=?")
                .params(modelId, providerId).query(Long.class).single() == 1;
        boolean capable = supportsPurpose(model.capabilities(), purpose);
        // A subtitle snapshot pins the actual destination. Legacy callers without an address
        // must keep the stricter revision check. Never forward evidence to a different endpoint.
        String changed = null;
        if (!linked || !model.modelIdentifier().equals(snapshot.path("modelIdentifier").asText())) changed = "模型或归属";
        else if (!capable || !model.enabled() || !provider.enabled()) changed = "模型能力或启用状态";
        else if (!supportsSubtitleProtocol(provider.apiProtocol(), purpose)
                || !provider.apiProtocol().equals(snapshot.path("apiProtocol").asText("OPENAI_COMPATIBLE"))) changed = "服务协议";
        else if (snapshot.hasNonNull("baseUrl") ? !provider.baseUrl().equals(snapshot.path("baseUrl").asText())
                : provider.revision() != snapshot.path("providerRevision").asLong()) changed = "服务地址或配置";
        else if (credentials.keyVersion() != snapshot.path("keyVersion").asInt()) changed = "密钥版本";
        if (changed != null) {
            throw ApiException.conflict("AI_CONFIG_CHANGED", "字幕识别的" + changed + "已变更，已停止发送数据。请核对供应商设置并保留原草稿。");
        }
        return new Connection(provider.baseUrl(), keys.decrypt(user, credentials.secret()), provider.timeoutMs(), provider.maxRetries());
    }

    static boolean supportsSubtitleProtocol(String protocol, String purpose) {
        return "OPENAI_COMPATIBLE".equals(protocol)
                || (LibreTranslateClient.PROTOCOL.equals(protocol) && "TRANSLATION".equals(purpose));
    }

    private Connection openAiConnection(long user, long provider) {
        var credentials = row(user, provider, false);
        if (!"OPENAI_COMPATIBLE".equals(credentials.view().apiProtocol())) throw protocolUnavailable();
        return connection(user, credentials);
    }

    private Connection connection(long user, ProviderRow row) {
        if (!row.view().enabled()) throw ApiException.badRequest("AI_PROVIDER_DISABLED", "请先启用供应商");
        return new Connection(row.view().baseUrl(), keys.decrypt(user, row.secret()),
                row.view().timeoutMs(), row.view().maxRetries());
    }

    private ApiException protocolUnavailable() {
        return ApiException.badRequest("AI_PROTOCOL_UNAVAILABLE", "此协议可保存配置，连接适配器尚未接入");
    }

    private Model model(long user, long model) {
        return jdbc.sql("""
                SELECT m.* FROM ai_model m JOIN ai_provider p ON p.id=m.provider_id WHERE p.user_id=? AND m.id=?
                """).params(user, model).query((rs, n) -> modelRow(rs)).optional().orElseThrow(ApiException::notFound);
    }

    private Model modelRow(ResultSet rs) throws SQLException {
        return new Model(rs.getString("id"), rs.getString("model_identifier"), rs.getString("display_name"),
                decode(rs.getString("capabilities_json")), rs.getBoolean("enabled"));
    }

    private ProviderRow row(long user, long provider, boolean lock) {
        return jdbc.sql("SELECT * FROM ai_provider WHERE user_id=? AND id=?" + (lock ? " FOR UPDATE" : ""))
                .params(user, provider).query((rs, n) -> providerRow(rs)).optional().orElseThrow(ApiException::notFound);
    }

    private ProviderRow providerRow(ResultSet rs) throws SQLException {
        byte[] secret = rs.getBytes("encrypted_key");
        var view = new Provider(rs.getString("id"), rs.getString("name"), rs.getString("provider_type"),
                rs.getString("api_protocol"), rs.getString("base_url"), secret == null ? "" : "••••••••", secret != null,
                rs.getBoolean("enabled"), rs.getInt("timeout_ms"), rs.getInt("max_retries"),
                decode(rs.getString("extra_config_json")), rs.getLong("revision"));
        return new ProviderRow(view, secret, rs.getInt("key_version"));
    }

    private JsonNode decode(String content) {
        try { return json.readTree(content); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Stored AI configuration is invalid"); }
    }

    static String str(JsonNode payload, String key, String defaultValue, int max) {
        if (!payload.has(key) || payload.get(key).isNull()) return defaultValue;
        JsonNode value = payload.get(key);
        if (!value.isTextual() || value.asText().strip().length() > max) {
            throw ApiException.badRequest("INVALID_" + key.toUpperCase(java.util.Locale.ROOT), "配置字段无效");
        }
        return value.asText().strip();
    }

    static long numericId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {}
        throw ApiException.badRequest("INVALID_ID", "资源 ID 无效");
    }
}
