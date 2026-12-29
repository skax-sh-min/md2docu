package com.md2docu;

import com.md2docu.model.UserSettings;
import com.md2docu.service.UserSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app-launcher.token=",
    "app-launcher.register.enabled=false",
    "app.pdf.font.paths="
})
@AutoConfigureMockMvc
class LauncherUnmanagedTest {
    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private UserSettingsService settingsService;

    @BeforeEach
    void useDefaultSettings() {
        when(settingsService.get()).thenReturn(new UserSettings());
    }

    @Test
    void conversionWorksWithoutLauncherAndShutdownRemainsUnavailable() throws Exception {
        mvc.perform(post("/api/convert/docx/text").contentType(MediaType.APPLICATION_JSON)
                .content("{\"markdown\":\"Hello\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.downloadUrl").isString());
        mvc.perform(get("/internal/launcher/stop-check")).andExpect(status().isNotFound());
        mvc.perform(post("/internal/launcher/shutdown")).andExpect(status().isNotFound());
    }
}
