package com.md2docu;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app-launcher.endpoints-enabled=false",
    "app-launcher.register.enabled=false",
    "app.pdf.font.paths="
})
@AutoConfigureMockMvc
class LauncherEndpointsDisabledTest {
    @Autowired private MockMvc mvc;

    @Test
    void disablingLauncherEndpointsAlsoDisablesCustomShutdown() throws Exception {
        mvc.perform(get("/internal/launcher/health")).andExpect(status().isNotFound());
        mvc.perform(get("/internal/launcher/stop-check")).andExpect(status().isNotFound());
        mvc.perform(post("/internal/launcher/shutdown")).andExpect(status().isNotFound());
    }
}
