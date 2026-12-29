package com.md2docu.service;

import com.md2docu.model.ConvertOptions;
import com.md2docu.util.ZipExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConversionStopGuardTest {
    private final MarkdownService markdown = mock(MarkdownService.class);
    private final HttpClient client = mock(HttpClient.class);
    private final ConvertService service = new ConvertService(markdown, mock(PdfConverter.class),
        mock(DocxConverter.class), mock(DocxToMarkdownConverter.class), mock(ZipExtractor.class),
        new ConversionResultStore(3600, 500, 268435456), client);

    @ParameterizedTest
    @ValueSource(strings = {"text", "file", "docx"})
    void reportsBusyUntilEachConversionFinishesEvenOnFailure(String mode) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("docx".equals(mode) ? "document.docx" : "document.md");
        when(file.getBytes()).thenAnswer(invocation -> {
            blockAndFail(entered, release);
            return new byte[0];
        });
        when(markdown.toHtml(anyString(), anyBoolean(), anyBoolean())).thenAnswer(invocation -> {
            blockAndFail(entered, release);
            return "";
        });
        when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
            .thenAnswer(invocation -> {
                blockAndFail(entered, release);
                return null;
            });

        assertThat(service.busyReason()).isEmpty();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> result = executor.submit(() -> {
                try {
                    switch (mode) {
                        case "text" -> service.convertText("Text", "docx", new ConvertOptions());
                        case "file" -> service.convertFile(file, "docx", new ConvertOptions());
                        case "docx" -> service.convertDocxToMd(file, false);
                        case "url" -> service.convertUrl("http://8.8.8.8/document.md", "docx", new ConvertOptions());
                        default -> throw new AssertionError(mode);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(service.busyReason()).contains("문서 변환 중");
            } finally {
                release.countDown();
            }
            assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalStateException.class);
        }
        assertThat(service.busyReason()).isEmpty();
    }

    @Test
    void staysBusyUntilAllConcurrentConversionsFinish() throws Exception {
        var entered = new CountDownLatch(2);
        var firstRelease = new CountDownLatch(1);
        var secondRelease = new CountDownLatch(1);
        when(markdown.toHtml(anyString(), anyBoolean(), anyBoolean())).thenAnswer(invocation -> {
            CountDownLatch release = invocation.getArgument(0, String.class).equals("first")
                ? firstRelease : secondRelease;
            blockAndFail(entered, release);
            return "";
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<?> first = executor.submit(() -> service.convertText("first", "docx", new ConvertOptions()));
            Future<?> second = executor.submit(() -> service.convertText("second", "docx", new ConvertOptions()));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                firstRelease.countDown();
                assertThatThrownBy(() -> first.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class);
                assertThat(service.busyReason()).isPresent();
            } finally {
                firstRelease.countDown();
                secondRelease.countDown();
            }
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalStateException.class);
        }
        assertThat(service.busyReason()).isEmpty();
    }

    @Test
    void rejectsAdditionalConversionsAtTheConfiguredConcurrencyLimit() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var limited = new ConvertService(markdown, mock(PdfConverter.class),
            mock(DocxConverter.class), mock(DocxToMarkdownConverter.class), mock(ZipExtractor.class),
            new ConversionResultStore(3600, 500, 268435456), client, 1);
        when(markdown.toHtml(anyString(), anyBoolean(), anyBoolean())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timed out");
            throw new IllegalStateException("Conversion failed");
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> limited.convertText("first", "docx", new ConvertOptions()));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> limited.convertText("second", "docx", new ConvertOptions()))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                    error -> assertThat(error.getStatusCode().value()).isEqualTo(429));
            release.countDown();
            assertThatThrownBy(() -> first.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalStateException.class);
        }
    }

    private static void blockAndFail(CountDownLatch entered, CountDownLatch release) throws InterruptedException {
        entered.countDown();
        if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
        throw new IllegalStateException("Conversion failed");
    }
}
