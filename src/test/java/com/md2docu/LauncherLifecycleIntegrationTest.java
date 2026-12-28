package com.md2docu;

import com.applauncher.spring.LauncherShutdown;
import com.md2docu.service.DocxConverter;
import com.md2docu.util.ImageResolver.LocalImagePaths;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LauncherLifecycleIntegrationTest {
    private int port;

    @Test
    void runningConversionBlocksStopCheckAndFinishesDuringGracefulShutdown() throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Md2docuApplication.class, Overrides.class)
                .run("--server.port=0", "--server.address=127.0.0.1", "--app-launcher.token=test-token",
                    "--app-launcher.register.enabled=false", "--app-launcher.lifecycle.enabled=false",
                    "--app.pdf.font.paths=", "--spring.lifecycle.timeout-per-shutdown-phase=15s")) {
            port = ((WebServerApplicationContext) context).getWebServer().getPort();
            exerciseGracefulShutdown(context);
        }
    }

    private void exerciseGracefulShutdown(ConfigurableApplicationContext context) throws Exception {
        DocxConverter converter = context.getBean(DocxConverter.class);
        LauncherShutdown shutdown = context.getBean(LauncherShutdown.class);
        var server = (TomcatWebServer) ((WebServerApplicationContext) context).getWebServer();
        var protocol = (AbstractProtocol<?>) server.getTomcat().getConnector().getProtocolHandler();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
            return new byte[] {1, 2, 3};
        }).when(converter).convert(anyString(), any(), nullable(LocalImagePaths.class), anyList());

        var client = HttpClient.newHttpClient();
        var conversion = client.sendAsync(request("/api/convert/docx/text")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"markdown\":\"Hello\"}")).build(),
            HttpResponse.BodyHandlers.ofString());
        CompletableFuture<Void> closed = null;
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            HttpResponse<String> busy = client.send(request("/internal/launcher/stop-check")
                .header("X-Launcher-Token", "test-token").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(busy.statusCode()).isEqualTo(200);
            assertThat(busy.body()).contains("\"ready\":false", "문서 변환 중");

            HttpResponse<String> denied = client.send(request("/internal/launcher/shutdown")
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(denied.statusCode()).isEqualTo(403);

            HttpResponse<String> accepted = client.send(request("/internal/launcher/shutdown")
                .header("X-Launcher-Token", "test-token")
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(accepted.statusCode()).isEqualTo(202);
            assertThat(accepted.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/json"));
            assertThat(accepted.body()).isEqualTo("{\"ready\":false,\"reason\":\"문서 변환 중\"}");
            HttpResponse<String> repeated = client.send(request("/internal/launcher/shutdown")
                .header("X-Launcher-Token", "test-token")
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(repeated.statusCode()).isEqualTo(202);
            assertThat(repeated.body()).isEqualTo("{\"ready\":false,\"reason\":\"문서 변환 중\"}");
            verify(shutdown).exitLater(anyString());

            // Substitute context.close() for the launcher's System.exit in this test JVM.
            closed = CompletableFuture.runAsync(context::close);
            await().atMost(Duration.ofSeconds(5)).until(protocol::isPaused);
            assertThat(closed).isNotDone();
            assertThat(conversion).isNotDone();
        } finally {
            release.countDown();
        }
        assertThat(conversion.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(closed).isNotNull();
        closed.get(10, TimeUnit.SECONDS);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(15));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Overrides {
        @Bean
        @Primary
        DocxConverter testDocxConverter() {
            return mock(DocxConverter.class);
        }

        @Bean
        @Primary
        LauncherShutdown testShutdown() {
            return mock(LauncherShutdown.class);
        }
    }
}
