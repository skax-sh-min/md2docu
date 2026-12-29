package com.md2docu.controller;

import com.applauncher.client.LauncherClient;
import com.applauncher.client.LauncherConnection;
import com.applauncher.client.LauncherException;
import com.applauncher.client.LauncherSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app-launcher.register.enabled=false", "app.pdf.font.paths="})
@AutoConfigureMockMvc
class LauncherAdminControllerTest {
    private static final String ENDPOINT = "/api/admin/launcher";
    private static final String ORIGIN = "http://localhost";
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Autowired private MockMvc mvc;
    @MockitoBean private LauncherClient client;
    @MockitoBean private LauncherConnection connection;

    @BeforeEach
    void setUp() {
        when(connection.status()).thenReturn(connection(LauncherConnection.State.MANAGED, null));
        when(client.settings()).thenReturn(new LauncherSettings(true, "http://127.0.0.1:7070",
            "secret-token", "md2docu", "0.2.0"));
        when(client.appId()).thenReturn("md2docu");
        when(client.status()).thenReturn(launcherStatus("http://127.0.0.1:7070", update(null)));
    }

    @Test
    void showsConnectedLocalLauncherWithoutExposingItsToken() throws Exception {
        var result = mvc.perform(get(ENDPOINT)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.available").value(true))
            .andExpect(jsonPath("$.update.current").value("0.1.0"))
            .andExpect(jsonPath("$.csrfToken").isNotEmpty()).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("secret-token");
        mvc.perform(get("/admin")).andExpect(status().isOk()).andExpect(view().name("admin"))
            .andExpect(header().string("Content-Security-Policy", "frame-ancestors 'none'"))
            .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    void hidesUnconnectedAndRemoteLaunchers() throws Exception {
        when(connection.status()).thenReturn(connection(LauncherConnection.State.CONNECTING, "http://127.0.0.1:7070"));
        mvc.perform(get(ENDPOINT)).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
        mvc.perform(get("/admin")).andExpect(status().isNotFound());
        when(connection.status()).thenReturn(connection(LauncherConnection.State.CONNECTED, "http://192.0.2.1:7070"));
        when(client.settings()).thenReturn(new LauncherSettings(true, "", "", "md2docu", ""));
        clearInvocations(client);
        mvc.perform(get(ENDPOINT)).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
        verify(client, never()).status();
    }

    @Test
    void allowsLocalRegisteredLauncherEvenWhenAppApiIsDisabled() throws Exception {
        when(connection.status()).thenReturn(connection(LauncherConnection.State.CONNECTED, "http://127.0.0.1:7070"));
        when(client.settings()).thenReturn(new LauncherSettings(true, "", "", "md2docu", ""));
        when(client.status()).thenReturn(new LauncherClient.Status(LauncherClient.Mode.UNMANAGED, null,
            "md2docu", null, null, null));
        mvc.perform(get(ENDPOINT)).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(true)).andExpect(jsonPath("$.mode").value("UNMANAGED"));
    }

    @Test
    void liveStatusRefreshesLauncherInsteadOfUsingCachedState() throws Exception {
        var waiting = update(new LauncherClient.Job("0.2.0", "waiting-stop", null, "변환 중", null));
        when(client.refresh()).thenReturn(launcherStatus("http://127.0.0.1:7070", waiting));
        mvc.perform(get(ENDPOINT)).andExpect(status().isOk())
            .andExpect(jsonPath("$.update.job").doesNotExist());
        verify(client, never()).refresh();
        mvc.perform(get(ENDPOINT).param("live", "true")).andExpect(status().isOk())
            .andExpect(jsonPath("$.update.job.stage").value("waiting-stop"));
        verify(client).refresh();
    }

    @Test
    void blocksRemoteProxyAndNonLocalHostRequests() throws Exception {
        mvc.perform(get(ENDPOINT).with(r -> { r.setRemoteAddr("192.0.2.5"); return r; }))
            .andExpect(status().isNotFound());
        mvc.perform(get(ENDPOINT).header("X-Forwarded-For", "127.0.0.1")).andExpect(status().isNotFound());
        mvc.perform(get(ENDPOINT).header("Forwarded", "for=127.0.0.1")).andExpect(status().isNotFound());
        mvc.perform(get(ENDPOINT).with(r -> { r.setServerName("example.com"); return r; }))
            .andExpect(status().isNotFound());
        mvc.perform(get("/admin").with(r -> { r.setRemoteAddr("192.0.2.5"); return r; }))
            .andExpect(status().isNotFound());
        verify(client, never()).status();
    }

    @Test
    void requiresSessionTokenAndSameOriginForMutations() throws Exception {
        var session = adminSession();
        mvc.perform(post(ENDPOINT + "/restart").session(session.session()).header("Origin", ORIGIN))
            .andExpect(status().isForbidden());
        mvc.perform(post(ENDPOINT + "/restart").session(session.session()).header("X-CSRF-Token", session.token()))
            .andExpect(status().isForbidden());
        mvc.perform(post(ENDPOINT + "/restart").session(session.session()).header("X-CSRF-Token", session.token())
                .header("Origin", "http://evil.example"))
            .andExpect(status().isForbidden());
        mvc.perform(post(ENDPOINT + "/restart").session(session.session()).header("X-CSRF-Token", session.token())
                .header("Origin", "//localhost"))
            .andExpect(status().isForbidden());
        mvc.perform(post(ENDPOINT + "/restart").session(session.session()).header("X-CSRF-Token", session.token())
                .header("Origin", ORIGIN).header("X-Forwarded-For", "127.0.0.1"))
            .andExpect(status().isNotFound());
        verify(client, never()).restart();
    }

    @Test
    void forwardsAuthorizedActionsAndValidatesDisplayedVersion() throws Exception {
        var session = adminSession();
        mvc.perform(action("/check", session)).andExpect(status().isAccepted());
        mvc.perform(action("/restart", session)).andExpect(status().isAccepted());
        mvc.perform(action("/cancel-restart", session)).andExpect(status().isConflict());
        mvc.perform(action("/apply", session).contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"0.2.0\"}"))
            .andExpect(status().isAccepted());
        mvc.perform(action("/apply", session).contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"0.3.0\"}"))
            .andExpect(status().isConflict());
        mvc.perform(action("/cancel", session)).andExpect(status().isConflict());
        when(client.status()).thenReturn(launcherStatus("http://127.0.0.1:7070",
            update(new LauncherClient.Job("0.2.0", "waiting-stop", null, "변환 중", null))));
        mvc.perform(action("/cancel", session)).andExpect(status().isAccepted());
        verify(client).check();
        verify(client).restart();
        verify(client).apply("0.2.0");
        verify(client).cancel();
        verify(client, never()).cancelLifecycle();
        when(client.status()).thenReturn(launcherStatus("http://127.0.0.1:7070",
            lifecycleUpdate(new LauncherClient.LifecycleOperation(
                "restart", "waiting-stop", null, "문서 변환 중", null))));
        mvc.perform(action("/cancel-restart", session)).andExpect(status().isAccepted());
        verify(client).cancelLifecycle();
    }

    @Test
    void reportsLauncherErrorsAndDoesNotAllowActionsWhenApiIsDisabled() throws Exception {
        var session = adminSession();
        doThrow(new LauncherException(429, "too many requests")).when(client).restart();
        mvc.perform(action("/restart", session)).andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.error").value("too many requests"));
        when(client.status()).thenReturn(new LauncherClient.Status(LauncherClient.Mode.UNMANAGED, null,
            "md2docu", null, null, null));
        mvc.perform(action("/check", session)).andExpect(status().isConflict());
        verify(client, never()).check();
    }

    private AdminSession adminSession() throws Exception {
        var result = mvc.perform(get(ENDPOINT)).andExpect(status().isOk()).andReturn();
        var token = mapper.readTree(result.getResponse().getContentAsString()).path("csrfToken").asText();
        return new AdminSession((MockHttpSession) result.getRequest().getSession(false), token);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder action(String path, AdminSession session) {
        return post(ENDPOINT + path).session(session.session()).header("Origin", ORIGIN)
            .header("X-CSRF-Token", session.token());
    }

    private static LauncherConnection.Status connection(LauncherConnection.State state, String url) {
        return new LauncherConnection.Status(state, "", null, url, 0, null, null);
    }

    private static LauncherClient.Status launcherStatus(String url, LauncherClient.Update update) {
        return new LauncherClient.Status(LauncherClient.Mode.OK, null, "md2docu", url, null, update);
    }

    private static LauncherClient.Update update(LauncherClient.Job job) {
        return new LauncherClient.Update("github", "0.1.0", "0.2.0", true, "notes", null,
            null, job, Map.of(), true, true, true);
    }

    private static LauncherClient.Update lifecycleUpdate(LauncherClient.LifecycleOperation operation) {
        return new LauncherClient.Update("github", "0.1.0", "0.2.0", true, "notes", null,
            null, null, Map.of(), operation, Map.of(), true, true, true);
    }

    private record AdminSession(MockHttpSession session, String token) {}
}
