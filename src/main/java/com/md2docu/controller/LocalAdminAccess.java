package com.md2docu.controller;

import com.applauncher.client.Hosts;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;

@Component
final class LocalAdminAccess {
    private static final String TOKEN_ATTRIBUTE = LocalAdminAccess.class.getName() + ".csrf";
    private final SecureRandom random = new SecureRandom();

    void requireLocal(HttpServletRequest request) {
        boolean loopbackPeer = Hosts.literal(request.getRemoteAddr())
            .map(address -> address.isLoopbackAddress()).orElse(false);
        String host = request.getServerName();
        boolean loopbackHost = "localhost".equalsIgnoreCase(host)
            || Hosts.literal(host).map(address -> address.isLoopbackAddress()).orElse(false);
        boolean forwarded = Collections.list(request.getHeaderNames()).stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .anyMatch(name -> name.equals("forwarded") || name.startsWith("x-forwarded-")
                || name.equals("x-real-ip") || name.equals("via"));
        if (!loopbackPeer || !loopbackHost || forwarded) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    String token(HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        synchronized (session) {
            String token = (String) session.getAttribute(TOKEN_ATTRIBUTE);
            if (token == null) {
                byte[] bytes = new byte[32];
                random.nextBytes(bytes);
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                session.setAttribute(TOKEN_ATTRIBUTE, token);
            }
            return token;
        }
    }

    void requireMutation(HttpServletRequest request) {
        requireLocal(request);
        HttpSession session = request.getSession(false);
        String token = session == null ? null : (String) session.getAttribute(TOKEN_ATTRIBUTE);
        String supplied = request.getHeader("X-CSRF-Token");
        if (!sameOrigin(request) || token == null || supplied == null
                || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자 요청을 확인할 수 없습니다.");
        }
    }

    private boolean sameOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || Collections.list(request.getHeaders("Origin")).size() != 1) return false;
        try {
            URI uri = new URI(origin);
            int port = uri.getPort() < 0 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort();
            return uri.getHost() != null && uri.getUserInfo() == null && uri.getRawQuery() == null
                && uri.getRawFragment() == null && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                && request.getScheme().equalsIgnoreCase(uri.getScheme())
                && (uri.getHost().equalsIgnoreCase(request.getServerName())
                    || Hosts.same(uri.getHost(), request.getServerName()))
                && port == request.getServerPort();
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
