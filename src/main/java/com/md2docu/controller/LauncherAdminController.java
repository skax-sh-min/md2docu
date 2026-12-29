package com.md2docu.controller;

import com.applauncher.client.Hosts;
import com.applauncher.client.LauncherClient;
import com.applauncher.client.LauncherConnection;
import com.applauncher.client.LauncherException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.Map;

@Controller
final class LauncherAdminController {
    private final LocalAdminAccess access;
    private final ObjectProvider<LauncherClient> clients;
    private final ObjectProvider<LauncherConnection> connections;
    private final Environment environment;

    LauncherAdminController(LocalAdminAccess access, ObjectProvider<LauncherClient> clients,
                            ObjectProvider<LauncherConnection> connections, Environment environment) {
        this.access = access;
        this.clients = clients;
        this.connections = connections;
        this.environment = environment;
    }

    @GetMapping("/admin")
    String page(HttpServletRequest request, HttpServletResponse response) {
        access.requireLocal(request);
        if (connected(false) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
        response.setHeader("X-Frame-Options", "DENY");
        return "admin";
    }

    @GetMapping("/api/admin/launcher")
    @ResponseBody
    ResponseEntity<Snapshot> status(HttpServletRequest request,
                                    @RequestParam(defaultValue = "false") boolean live) {
        access.requireLocal(request);
        Connected connected = connected(live);
        Snapshot snapshot = connected == null
            ? new Snapshot(false, null, null, null, null, null, null)
            : new Snapshot(true, access.token(request), connected.connection().state().name(),
                connected.url(), connected.client().appId(), connected.status().mode().name(), connected.status().update());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(snapshot);
    }

    @PostMapping("/api/admin/launcher/check")
    @ResponseBody
    ResponseEntity<Map<String, String>> check(HttpServletRequest request) {
        Connected connected = requireAction(request);
        if (!connected.status().update().canCheck()) throw unavailable();
        connected.client().check();
        return accepted("업데이트 확인을 요청했습니다.");
    }

    @PostMapping("/api/admin/launcher/apply")
    @ResponseBody
    ResponseEntity<Map<String, String>> apply(HttpServletRequest request, @RequestBody ApplyRequest body) {
        Connected connected = requireAction(request);
        LauncherClient.Update update = connected.status().update();
        if (body == null || !update.canApply() || !update.available() || update.latest() == null
                || !update.latest().equals(body.version())) throw unavailable();
        connected.client().apply(body.version());
        return accepted("업데이트 적용을 요청했습니다. 완료 여부를 다시 확인하세요.");
    }

    @PostMapping("/api/admin/launcher/cancel")
    @ResponseBody
    ResponseEntity<Map<String, String>> cancel(HttpServletRequest request) {
        Connected connected = requireAction(request);
        LauncherClient.Update update = connected.status().update();
        if (!update.canApply() || update.job() == null || !"waiting-stop".equals(update.job().stage())) throw unavailable();
        connected.client().cancel();
        return accepted("업데이트 대기 취소를 요청했습니다.");
    }

    @PostMapping("/api/admin/launcher/restart")
    @ResponseBody
    ResponseEntity<Map<String, String>> restart(HttpServletRequest request) {
        Connected connected = requireAction(request);
        if (!connected.status().update().canRestart()) throw unavailable();
        connected.client().restart();
        return accepted("md2docu 재시작을 요청했습니다. 잠시 후 다시 연결됩니다.");
    }

    @PostMapping("/api/admin/launcher/cancel-restart")
    @ResponseBody
    ResponseEntity<Map<String, String>> cancelRestart(HttpServletRequest request) {
        Connected connected = requireAction(request);
        LauncherClient.Update update = connected.status().update();
        if (!update.canRestart() || update.lifecycleOperation() == null
                || !"restart".equals(update.lifecycleOperation().operation())
                || !"waiting-stop".equals(update.lifecycleOperation().stage())) {
            throw unavailable();
        }
        connected.client().cancelLifecycle();
        return accepted("md2docu 재시작 대기 취소를 요청했습니다.");
    }

    @ExceptionHandler(LauncherException.class)
    @ResponseBody
    ResponseEntity<Map<String, String>> launcherFailure(LauncherException exception) {
        int status = exception.status();
        if (status < 400 || status > 599) status = 502;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(Map.of("error", exception.getMessage()));
    }

    private Connected requireAction(HttpServletRequest request) {
        access.requireMutation(request);
        Connected connected = connected(false);
        if (connected == null || connected.status().mode() != LauncherClient.Mode.OK || connected.status().update() == null) {
            throw unavailable();
        }
        return connected;
    }

    private Connected connected(boolean live) {
        LauncherClient client = clients.getIfAvailable();
        LauncherConnection connection = connections.getIfAvailable();
        if (client == null || connection == null) return null;
        LauncherConnection.Status registration = connection.status();
        if (registration.state() != LauncherConnection.State.CONNECTED
                && registration.state() != LauncherConnection.State.MANAGED) return null;
        String url = client.settings().url();
        if (url.isBlank()) url = registration.launcherUrl();
        if (url == null || url.isBlank()) url = environment.getProperty("LAUNCHER_LIFECYCLE_URL", "");
        String localUrl = localUrl(url);
        if (localUrl == null) return null;
        LauncherClient.Status status = live ? client.refresh() : client.status();
        if (status.mode() != LauncherClient.Mode.OK && status.mode() != LauncherClient.Mode.UNMANAGED) return null;
        if (status.launcherUrl() != null && localUrl(status.launcherUrl()) == null) return null;
        return new Connected(client, registration, status, localUrl);
    }

    private String localUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || Hosts.classify(uri.getHost()) != Hosts.Where.THIS_MACHINE) return null;
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "현재 이 작업을 실행할 수 없습니다.");
    }

    private static ResponseEntity<Map<String, String>> accepted(String message) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Map.of("message", message));
    }

    record ApplyRequest(String version) {}
    record Snapshot(boolean available, String csrfToken, String connection, String launcherUrl,
                    String appId, String mode, LauncherClient.Update update) {}
    private record Connected(LauncherClient client, LauncherConnection.Status connection,
                             LauncherClient.Status status, String url) {}
}
