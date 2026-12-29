package com.md2docu;

import com.md2docu.service.ConvertService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.pdf.font.paths=", "app.http.max-json-bytes=16"
})
class JsonRequestLimitTest {
    @LocalServerPort private int port;
    @MockitoBean private ConvertService service;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsOversizedJsonWithKnownOrChunkedLength(boolean chunked) throws Exception {
        byte[] bytes = "{\"markdown\":\"xxxxxxxx\"}".getBytes(StandardCharsets.UTF_8);
        HttpRequest.BodyPublisher body = chunked
            ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
            : HttpRequest.BodyPublishers.ofByteArray(bytes);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/convert/docx/text"))
            .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
            .POST(body).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(response.body()).contains("최대 허용량 16바이트");
        verifyNoInteractions(service);
    }
}
