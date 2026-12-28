package com.md2docu.controller;

import com.applauncher.client.LauncherClient;
import com.applauncher.client.LauncherConnection;
import com.applauncher.client.LauncherSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"app-launcher.register.enabled=false", "app.pdf.font.paths="})
class LauncherAdminCookieTest {
    @Autowired private WebServerApplicationContext context;
    @MockitoBean private LauncherClient client;
    @MockitoBean private LauncherConnection connection;

    @Test
    void adminSessionUsesAppSpecificCookie() throws Exception {
        when(connection.status()).thenReturn(new LauncherConnection.Status(
            LauncherConnection.State.MANAGED, "", null, null, 0, null, null));
        when(client.settings()).thenReturn(new LauncherSettings(true, "http://127.0.0.1:7070",
            "test-token", "md2docu", "1.0"));
        when(client.appId()).thenReturn("md2docu");
        when(client.status()).thenReturn(new LauncherClient.Status(LauncherClient.Mode.OK, null,
            "md2docu", "http://127.0.0.1:7070", null, null));
        int port = context.getWebServer().getPort();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/launcher"))
            .GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Set-Cookie"))
            .anyMatch(cookie -> cookie.startsWith("MD2DOCU_SESSION="));
    }
}
