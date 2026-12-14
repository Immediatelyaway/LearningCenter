package io.lingua.workspace.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AppleIdentityTest {
    @Test void onlyAcceptsSignedCurrentAudienceAndChallenge() throws Exception {
        var pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var pub = (RSAPublicKey) pair.getPublic();
        var json = new ObjectMapper();
        var b64 = Base64.getUrlEncoder().withoutPadding();
        var keys = json.createArrayNode();
        keys.addObject().put("kid","test").put("kty","RSA").put("use","sig")
                .put("n",b64.encodeToString(pub.getModulus().toByteArray()))
                .put("e",b64.encodeToString(pub.getPublicExponent().toByteArray()));
        String body = b64.encodeToString(json.writeValueAsBytes(Map.of("alg","RS256","kid","test")))+"."
                + b64.encodeToString(json.writeValueAsBytes(Map.of("iss","https://appleid.apple.com","sub","u",
                "nonce","abc","iat",500,"exp",600,"aud","io.test")));
        var signature=Signature.getInstance("SHA256withRSA");
        signature.initSign(pair.getPrivate());
        signature.update(body.getBytes());
        var login=new AppleIdentity.Login(body+"."+b64.encodeToString(signature.sign()),"abc");
        var ids=Set.of("io.test");
        assertThat(AppleIdentity.verify(json,login,keys,ids,520)).isEqualTo("u");
        assertThatThrownBy(()->AppleIdentity.verify(json,login,keys,ids,600)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->AppleIdentity.verify(json,login,keys,Set.of("other"),520)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->AppleIdentity.verify(json,new AppleIdentity.Login(login.token(),"x"),keys,ids,520)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->AppleIdentity.verify(json,new AppleIdentity.Login(login.token().replace(".",".x"),"abc"),keys,ids,520)).isInstanceOf(Exception.class);
    }
}
