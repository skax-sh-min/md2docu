package com.md2docu.controller;

import com.md2docu.model.UserSettings;
import com.md2docu.service.FontService;
import com.md2docu.service.UserSettingsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final UserSettingsService settingsService;
    private final FontService fontService;
    private final WebCsrfProtection csrf;

    public SettingsController(UserSettingsService settingsService, FontService fontService, WebCsrfProtection csrf) {
        this.settingsService = settingsService;
        this.fontService = fontService;
        this.csrf = csrf;
    }

    @GetMapping
    public ResponseEntity<UserSettings> get() {
        return ResponseEntity.ok(settingsService.get());
    }

    @PutMapping
    public ResponseEntity<UserSettings> save(HttpServletRequest request, @RequestBody UserSettings settings) throws IOException {
        csrf.requireMutation(request);
        return ResponseEntity.ok(settingsService.save(settings));
    }

    @GetMapping("/defaults")
    public ResponseEntity<UserSettings> defaults() {
        return ResponseEntity.ok(new UserSettings());
    }

    @PostMapping("/reset")
    public ResponseEntity<UserSettings> reset(HttpServletRequest request) throws IOException {
        csrf.requireMutation(request);
        return ResponseEntity.ok(settingsService.reset());
    }

    @GetMapping("/fonts")
    public ResponseEntity<List<String>> getFonts() {
        return ResponseEntity.ok(fontService.getAvailableFamilies());
    }

    @GetMapping("/csrf")
    public ResponseEntity<Map<String, String>> csrf(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Map.of("token", csrf.token(request)));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> handleIo(IOException e) {
        return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleInvalidSettings(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(UncheckedIOException.class)
    public ResponseEntity<Map<String, String>> handleUncheckedIo(UncheckedIOException e) {
        return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
    }
}
