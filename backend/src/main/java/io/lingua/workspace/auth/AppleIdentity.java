package io.lingua.workspace.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.user.AccountService;
import jakarta.validation.constraints.*;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AppleIdentity {
    record Login(@NotBlank @Size(max=8192) String token, @NotNull @Pattern(regexp="[0-9a-f]{64}") String nonce) {}
    private static final String ISSUER = "https://appleid.apple.com";
    private static final Base64.Decoder URL64 = Base64.getUrlDecoder();
    private final Set<String> audiences;
    private final ObjectMapper json;
    private final StringRedisTemplate redis;
    private final JdbcClient db;
    private final AccountService accounts;
    private JsonNode keys;
    private long refreshAt;

    AppleIdentity(@Value("${APPLE_CLIENT_IDS:}") String ids, ObjectMapper json, StringRedisTemplate redis,
                  JdbcClient db, AccountService accounts) {
        this.audiences = new HashSet<>(Arrays.asList(ids.split(",")));
        audiences.removeIf(String::isBlank);
        this.json=json; this.redis=redis; this.db=db; this.accounts=accounts;
    }
    String challenge() {
        if (audiences.isEmpty()) throw ApiException.conflict("APPLE_DISABLED","尚未配置 Apple 登录");
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String nonce = HexFormat.of().formatHex(bytes);
        redis.opsForValue().set("lingua:apple:"+nonce,"1",Duration.ofMinutes(5));
        return nonce;
    }

    @Transactional
    public AccountService.Profile login(Login input) {
        if (audiences.isEmpty() || !Boolean.TRUE.equals(redis.delete("lingua:apple:"+input.nonce()))) throw invalid();
        String hash;
        try {
            String subject = verify(json, input, keySet(), audiences, Instant.now().getEpochSecond());
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(subject.getBytes(StandardCharsets.UTF_8)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw invalid();
        } catch (Exception e) { throw invalid(); }
        var existing = db.sql("SELECT user_id FROM apple_identity WHERE subject_hash=?").param(hash).query(Long.class).optional();
        if (existing.isPresent()) return accounts.profile(existing.get());
        // Never link an existing password account based on an email claim or a client-provided ID.
        String name = "apple_" + UUID.randomUUID().toString().replace("-","");
        var profile = accounts.register(name,name+"@apple.invalid",UUID.randomUUID().toString());
        db.sql("INSERT INTO apple_identity(subject_hash,user_id) VALUES(?,?)").params(hash,profile.id()).update();
        return accounts.update(Long.parseLong(profile.id()),"Apple 用户",null);
    }

    private synchronized JsonNode keySet() throws Exception {
        if (keys == null || System.currentTimeMillis() >= refreshAt) {
            var response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build().send(
                    HttpRequest.newBuilder(URI.create(ISSUER+"/auth/keys")).timeout(Duration.ofSeconds(8)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode()!=200) throw invalid();
            keys = json.readTree(response.body()).path("keys");
            refreshAt = System.currentTimeMillis()+3600000;
        }
        return keys;
    }

    static String verify(ObjectMapper json, Login input, JsonNode keys, Set<String> audiences, long now) throws Exception {
        String[] parts = input.token().split("\\.",-1);
        if (parts.length!=3) throw invalid();
        JsonNode header=json.readTree(URL64.decode(parts[0]));
        String kid=header.path("kid").asText("");
        if (!"RS256".equals(header.path("alg").asText()) || kid.isBlank()) throw invalid();
        for (var key:keys) {
            if (!kid.equals(key.path("kid").asText()) || !"RSA".equals(key.path("kty").asText())
                    || !"sig".equals(key.path("use").asText())) continue;
            var rsa = new RSAPublicKeySpec(new BigInteger(1,URL64.decode(key.path("n").asText())),
                    new BigInteger(1,URL64.decode(key.path("e").asText())));
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(rsa));
            signature.update((parts[0]+"."+parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(URL64.decode(parts[2]))) throw invalid();
            var claims=json.readTree(URL64.decode(parts[1]));
            String subject=claims.path("sub").asText("");
            if (ISSUER.equals(claims.path("iss").asText()) && audiences.contains(claims.path("aud").asText())
                    && input.nonce().equals(claims.path("nonce").asText()) && claims.path("exp").asLong()>now
                    && claims.path("iat").asLong()>=now-360 && claims.path("iat").asLong()<=now+60 && !subject.isBlank())
                return subject;
        }
        throw invalid();
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED,"APPLE_LOGIN_FAILED","无法验证 Apple 登录，请重试");
    }
}
