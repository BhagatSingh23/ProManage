package com.promanage.common.web;

import com.promanage.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

/**
 * Resolves the effective client IP address while resisting X-Forwarded-For spoofing.
 * Forwarded headers are consulted only when the immediate TCP peer is in
 * {@code app.security.trusted-proxies}, and the chain is walked right-to-left.
 */
@Component
public class ClientIpResolver {

    private static final Pattern IPV4_PATTERN =
        Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_CHARS_PATTERN =
        Pattern.compile("^[0-9a-fA-F:.]+$");

    private final List<IpAddressMatcher> trustedMatchers;

    public ClientIpResolver(AppProperties properties) {
        List<String> configured = properties.getSecurity().getTrustedProxies();
        List<IpAddressMatcher> matchers = new ArrayList<>();
        if (configured != null) {
            for (String entry : configured) {
                if (entry != null && !entry.isBlank()) {
                    matchers.add(new IpAddressMatcher(entry.trim()));
                }
            }
        }
        this.trustedMatchers = List.copyOf(matchers);
    }

    public static String resolve(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    public String resolveTrusted(HttpServletRequest request) {
        String remoteNormalized = parseLiteralIp(request.getRemoteAddr());
        String fallback = remoteNormalized != null ? remoteNormalized : "unknown";
        if (remoteNormalized == null || !isTrustedProxy(remoteNormalized)) {
            return fallback;
        }

        List<String> chain = extractForwardedChain(request);
        if (chain.isEmpty()) {
            return fallback;
        }

        // Walk right-to-left: strip trusted proxies until we reach the first untrusted hop.
        String leftmostValid = null;
        for (int i = chain.size() - 1; i >= 0; i--) {
            String normalized = parseLiteralIp(chain.get(i));
            if (normalized == null) {
                // Malformed entry in the untrusted/forwarded chain -> reject header entirely.
                return fallback;
            }
            leftmostValid = normalized;
            if (!isTrustedProxy(normalized)) {
                return normalized;
            }
        }
        return leftmostValid != null ? leftmostValid : fallback;
    }

    private boolean isTrustedProxy(String ip) {
        for (IpAddressMatcher matcher : trustedMatchers) {
            if (matcher.matches(ip)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> extractForwardedChain(HttpServletRequest request) {
        List<String> tokens = new ArrayList<>();
        Enumeration<String> headers = request.getHeaders("X-Forwarded-For");
        if (headers == null) {
            return tokens;
        }
        while (headers.hasMoreElements()) {
            String header = headers.nextElement();
            if (header == null) {
                continue;
            }
            String[] parts = header.split(",", -1);
            for (String part : parts) {
                tokens.add(part.trim());
            }
        }
        return tokens;
    }

    static String parseLiteralIp(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        // Strip optional IPv6 zone index only if needed? No, reject zone IDs or hostnames.
        var v4 = IPV4_PATTERN.matcher(trimmed);
        if (v4.matches()) {
            for (int g = 1; g <= 4; g++) {
                int octet = Integer.parseInt(v4.group(g));
                if (octet < 0 || octet > 255) {
                    return null;
                }
            }
            try {
                return InetAddress.getByName(trimmed).getHostAddress();
            } catch (Exception ex) {
                return null;
            }
        }
        if (trimmed.contains(":") && IPV6_CHARS_PATTERN.matcher(trimmed).matches()) {
            try {
                return InetAddress.getByName(trimmed).getHostAddress();
            } catch (Exception ex) {
                return null;
            }
        }
        return null;
    }
}
