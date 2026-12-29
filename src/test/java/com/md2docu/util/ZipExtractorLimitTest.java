package com.md2docu.util;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipExtractorLimitTest {
    @Test
    void rejectsTooManyAndDuplicateEntries() throws Exception {
        var extractor = configured();
        ReflectionTestUtils.setField(extractor, "maxEntries", 2);
        assertThatThrownBy(() -> extractor.extract(zip("a.md", "b.md", "c.md")))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(413));
        ReflectionTestUtils.setField(extractor, "maxEntries", 10);
        byte[] duplicate = zip("a.md", "b.md");
        for (int i = 0; i <= duplicate.length - 4; i++) {
            if (new String(duplicate, i, 4, StandardCharsets.US_ASCII).equals("b.md")) duplicate[i] = 'a';
        }
        assertThatThrownBy(() -> extractor.extract(duplicate))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(400));
    }

    private static ZipExtractor configured() {
        var extractor = new ZipExtractor();
        ReflectionTestUtils.setField(extractor, "maxExtractBytes", 1024L);
        return extractor;
    }

    private static byte[] zip(String... names) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write('x');
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
