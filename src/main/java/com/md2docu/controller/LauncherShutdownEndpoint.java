package com.md2docu.controller;

import com.applauncher.client.LauncherRequestGuard;
import com.applauncher.client.StopCheck;
import com.applauncher.client.StopGuard;
import com.applauncher.spring.LauncherEndpoints;
import com.applauncher.spring.LauncherShutdown;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${app-launcher.base-path:/internal/launcher}")
@ConditionalOnProperty(prefix = "app-launcher", name = {"enabled", "endpoints-enabled"},
    havingValue = "true", matchIfMissing = true)
final class LauncherShutdownEndpoint extends LauncherEndpoints {
    private final ObjectProvider<StopGuard> stopGuards;

    LauncherShutdownEndpoint(LauncherRequestGuard guard, ObjectProvider<StopGuard> stopGuards,
                             LauncherShutdown shutdown, ApplicationEventPublisher events) {
        super(guard, stopGuards, shutdown, events);
        this.stopGuards = stopGuards;
    }

    @Override
    @PostMapping("/shutdown")
    public ResponseEntity<String> shutdown(HttpServletRequest request) {
        ResponseEntity<String> response = super.shutdown(request);
        if (response.getStatusCode() != HttpStatus.ACCEPTED) return response;
        StopCheck.Answer answer = StopCheck.evaluate(stopGuards.orderedStream().toList());
        return answer.ready() ? response
            : ResponseEntity.status(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body(answer.json());
    }
}
