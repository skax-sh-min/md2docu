package com.md2docu;

import com.applauncher.spring.LauncherShutdown;
import com.md2docu.model.ConvertOptions;
import com.md2docu.model.UserSettings;
import com.md2docu.service.ConvertService;
import com.md2docu.service.UserSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app-launcher.token=test-token",
    "app-launcher.register.enabled=false",
    "app.pdf.font.paths="
})
@AutoConfigureMockMvc
class LauncherEndpointsTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ConvertService convertService;

    @MockitoBean
    private LauncherShutdown shutdown;

    @MockitoBean
    private UserSettingsService settingsService;

    @BeforeEach
    void useDefaultSettings() {
        when(settingsService.get()).thenReturn(new UserSettings());
    }

    @Test
    void healthAndStopCheckUseAutoConfiguredEndpoints() throws Exception {
        mvc.perform(get("/internal/launcher/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/internal/launcher/stop-check").header("X-Launcher-Token", "test-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ready").value(true));
    }

    @Test
    void shutdownRequiresTokenAndRejectsProxyRequests() throws Exception {
        mvc.perform(post("/internal/launcher/shutdown"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/launcher/shutdown")
                .header("X-Launcher-Token", "test-token").header("X-Forwarded-For", "127.0.0.1"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(shutdown);
        mvc.perform(post("/internal/launcher/shutdown").header("X-Launcher-Token", "test-token"))
            .andExpect(status().isAccepted());
        verify(shutdown).exitLater(anyString());
    }

    @Test
    void stopCheckReturnsReadyAfterSuccessfulAndFailedConversions() throws Exception {
        convertService.convertText("Hello", "docx", new ConvertOptions());
        mvc.perform(get("/internal/launcher/stop-check").header("X-Launcher-Token", "test-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ready").value(true));
        assertThatThrownBy(() -> convertService.convertText("", "docx", new ConvertOptions()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        mvc.perform(get("/internal/launcher/stop-check").header("X-Launcher-Token", "test-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ready").value(true));
    }
}
