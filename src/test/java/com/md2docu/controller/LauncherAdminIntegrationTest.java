package com.md2docu.controller;

import com.applauncher.client.LauncherClient;
import com.applauncher.client.LauncherConnection;
import com.applauncher.client.LauncherSettings;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LauncherAdminIntegrationTest {
    @Test
    void realLauncherClientRefreshesWaitingStateAndCancels() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var waiting = new AtomicBoolean();
        var lifecycleWaiting = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/apps/md2docu/update", exchange -> {
            try (exchange) {
                if (!"Bearer test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
                String body = """
                    {"source":"github","current":"1.0","latest":"2.0","available":true,
                     "canCheck":true,"canApply":true,"canRestart":true%s%s}
                    """.formatted(waiting.get() ? """
                    ,"job":{"version":"2.0","stage":"waiting-stop","waitReason":"busy"}
                    """ : "", lifecycleWaiting.get() ? """
                    ,"lifecycleOperation":{"operation":"restart","stage":"waiting-stop","waitReason":"문서 변환 중"}
                    """ : "");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.createContext("/apps/md2docu/lifecycle/cancel", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
                exchange.sendResponseHeaders(202, -1);
            }
        });
        server.start();
        try {
            var client = new LauncherClient(new LauncherSettings(true, "http://127.0.0.1:" + server.getAddress().getPort(),
                "test-token", "md2docu", "1.0"));
            var connection = new LauncherConnection();
            connection.markManaged("managed");
            var beans = new DefaultListableBeanFactory();
            beans.registerSingleton("client", client);
            beans.registerSingleton("connection", connection);
            var controller = new LauncherAdminController(new LocalAdminAccess(), beans.getBeanProvider(LauncherClient.class),
                beans.getBeanProvider(LauncherConnection.class), new MockEnvironment());
            var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionHandler()).build();
            var result = mvc.perform(get("/api/admin/launcher")).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true)).andExpect(jsonPath("$.update.latest").value("2.0"))
                .andExpect(jsonPath("$.update.canCheck").value(true)).andReturn();
            var token = JsonMapper.builder().build().readTree(result.getResponse().getContentAsString()).path("csrfToken").asText();
            var session = (MockHttpSession) result.getRequest().getSession(false);
            mvc.perform(post("/api/admin/launcher/check").session(session).header("Origin", "http://localhost")
                    .header("X-CSRF-Token", token))
                .andExpect(status().isAccepted());
            waiting.set(true);
            mvc.perform(get("/api/admin/launcher").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.update.job").doesNotExist());
            mvc.perform(get("/api/admin/launcher").param("live", "true").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.update.job.stage").value("waiting-stop"));
            mvc.perform(post("/api/admin/launcher/cancel").session(session).header("Origin", "http://localhost")
                    .header("X-CSRF-Token", token))
                .andExpect(status().isAccepted());
            lifecycleWaiting.set(true);
            mvc.perform(get("/api/admin/launcher").param("live", "true").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath(
                    "$.update.lifecycleOperation.stage").value("waiting-stop"));
            mvc.perform(post("/api/admin/launcher/cancel-restart").session(session).header("Origin", "http://localhost")
                    .header("X-CSRF-Token", token))
                .andExpect(status().isAccepted());
            assertThat(requests).containsExactly("GET /apps/md2docu/update", "POST /apps/md2docu/update/check",
                "GET /apps/md2docu/update", "GET /apps/md2docu/update", "POST /apps/md2docu/update/cancel",
                "GET /apps/md2docu/update", "POST /apps/md2docu/lifecycle/cancel");
        } finally {
            server.stop(0);
        }
    }
}
