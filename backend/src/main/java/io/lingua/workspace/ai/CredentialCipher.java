package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class CredentialCipher {
    private static final int NONCE_LENGTH = 12;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    CredentialCipher(@Value("${workspace.ai.encryption-key:}") String encoded) {
        if (encoded.isBlank()) {
            key = null;
            return;
        }
        byte[] bytes = Base64.getDecoder().decode(encoded.strip());
        if (bytes.length != 32) throw new IllegalArgumentException("AI_ENCRYPTION_KEY must encode 32 bytes");
        key = new SecretKeySpec(bytes, "AES");
    }

    byte[] encrypt(long user, String value) {
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        byte[] encrypted = apply(Cipher.ENCRYPT_MODE, user, nonce, value.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
    }

    String decrypt(long user, byte[] stored) {
        if (stored == null) return null;
        var buffer = ByteBuffer.wrap(stored);
        byte[] nonce = new byte[NONCE_LENGTH];
        buffer.get(nonce);
        byte[] encrypted = new byte[buffer.remaining()];
        buffer.get(encrypted);
        return new String(apply(Cipher.DECRYPT_MODE, user, nonce, encrypted), StandardCharsets.UTF_8);
    }

    private byte[] apply(int mode, long user, byte[] nonce, byte[] value) {
        if (key == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_ENCRYPTION_UNAVAILABLE", "部署尚未配置 AI 凭据加密");
        }
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(ByteBuffer.allocate(Long.BYTES).putLong(user).array());
            return cipher.doFinal(value);
        } catch (GeneralSecurityException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_CREDENTIAL_UNAVAILABLE", "AI 凭据暂不可用");
        }
    }
}
