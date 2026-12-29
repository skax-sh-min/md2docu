package com.md2docu.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"app-launcher.enabled=false", "app.pdf.font.paths="})
@AutoConfigureMockMvc
class LauncherAdminDisabledTest {
    @Autowired private MockMvc mvc;

    @Test
    void startsNormallyAndHidesAdminWhenIntegrationIsDisabled() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/launcher")).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(false));
        mvc.perform(get("/admin")).andExpect(status().isNotFound());
    }
}
