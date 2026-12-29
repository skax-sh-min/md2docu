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

@Component
public class WebCsrfProtection {
    private static final String TOKEN_ATTRIBUTE = WebCsrfProtection.class.getName() + ".token";
    private final SecureRandom random = new SecureRandom();

    public String token(HttpServletRequest request) {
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

    public void requireMutation(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        String expected = session == null ? null : (String) session.getAttribute(TOKEN_ATTRIBUTE);
        String supplied = request.getHeader("X-CSRF-Token");
        if (!sameOrigin(request) || expected == null || supplied == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "설정 요청을 확인할 수 없습니다.");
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
