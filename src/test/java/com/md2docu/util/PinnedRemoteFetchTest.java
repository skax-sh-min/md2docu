package com.md2docu.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PinnedRemoteFetchTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "http://127.0.0.1/a.md", "http://10.0.0.1/a.md", "http://100.64.0.1/a.md",
        "http://169.254.169.254/a.md", "http://192.168.1.1/a.md",
        "http://224.0.0.1/a.md", "http://[::1]/a.md", "http://[fd00::1]/a.md"
    })
    void rejectsNonPublicLiteralAddresses(String url) {
        assertThatThrownBy(() -> PinnedRemoteFetch.resolvePublic(URI.create(url)))
            .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void allowsPublicLiteralAndPinsItsAddress() throws Exception {
        var target = PinnedRemoteFetch.resolvePublic(URI.create("https://8.8.8.8/a.md"));
        assertThat(target.address().getHostAddress()).isEqualTo("8.8.8.8");
    }
}
