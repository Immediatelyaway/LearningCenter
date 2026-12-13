package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ProviderAddress {
    private final Set<String> privateHosts;
    private final URI localOllama;

    ProviderAddress(@Value("${workspace.ai.allowed-private-hosts:}") String allowed,
                    @Value("${workspace.ai.local-ollama-url:}") String local) {
        privateHosts = Arrays.stream(allowed.split(",")).map(s -> s.strip().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        localOllama = local.isBlank() ? null : URI.create(local.strip().replaceFirst("/+$", ""));
        if (localOllama != null && (!"http".equals(localOllama.getScheme()) || localOllama.getHost() == null
                || localOllama.getUserInfo() != null || localOllama.getQuery() != null || localOllama.getFragment() != null
                || localOllama.getPort() <= 0 || localOllama.getPort() > 65535 || !"/v1".equals(localOllama.getRawPath()))) {
            throw new IllegalArgumentException("AI_LOCAL_OLLAMA_URL must point to the configured HTTP service with /v1");
        }
    }

    String localOllamaUrl() {
        return localOllama == null ? "" : localOllama.toString();
    }

    URI parse(String input) {
        try {
            URI address = URI.create(input.strip().replaceFirst("/+$", ""));
            if (address.getHost() == null || address.getUserInfo() != null || address.getQuery() != null
                    || address.getFragment() != null || address.getPort() > 65535 || address.getPort() == 0
                    || !(address.getScheme().equalsIgnoreCase("https")
                    || address.getScheme().equalsIgnoreCase("http") && privateAllowed(address))) {
                throw rejected();
            }
            return address;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw rejected();
        }
    }

    InetAddress[] resolve(URI address) {
        InetAddress[] resolved;
        try {
            resolved = InetAddress.getAllByName(address.getHost());
        } catch (UnknownHostException e) {
            throw ApiException.badRequest("AI_DNS_ERROR", "无法解析供应商域名");
        }
        if (!privateAllowed(address) && Arrays.stream(resolved).anyMatch(ip -> !isPublic(ip))) {
            throw rejected();
        }
        return resolved;
    }

    private boolean privateAllowed(URI address) {
        return address.equals(localOllama) || privateHosts.contains(address.getHost().toLowerCase(Locale.ROOT));
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] value = address.getAddress();
        int first = Byte.toUnsignedInt(value[0]);
        int second = Byte.toUnsignedInt(value[1]);
        int third = Byte.toUnsignedInt(value[2]);
        if (address instanceof Inet4Address) {
            return first != 0 && first != 10 && first != 127 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 192 && (second == 0 || second == 168 || second == 88 && third == 99))
                    && !(first == 198 && (second == 18 || second == 19 || second == 51 && third == 100))
                    && !(first == 203 && second == 0 && third == 113);
        }
        return (first & 0xe0) == 0x20
                && !(first == 0x20 && second == 1 && (third <= 1 || third == 0x0d && value[3] == (byte) 0xb8))
                && !(first == 0x20 && second == 2)
                && !(first == 0x3f && second == 0xff);
    }

    private static ApiException rejected() {
        return ApiException.badRequest("AI_ADDRESS_REJECTED", "供应商地址需使用 HTTPS 和允许访问的网络目标");
    }
}
