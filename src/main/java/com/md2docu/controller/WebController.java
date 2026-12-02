package com.md2docu.controller;

import com.md2docu.util.PageLayout;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class WebController {

    private final ObjectProvider<BuildProperties> buildProperties;

    public WebController(ObjectProvider<BuildProperties> buildProperties) {
        this.buildProperties = buildProperties;
    }

    @GetMapping("/")
    public String index(Model model) {
        model.addAttribute("minBodyWidthMm", PageLayout.MIN_BODY_WIDTH_MM);
        model.addAttribute("minBodyHeightMm", PageLayout.MIN_BODY_HEIGHT_MM);
        BuildProperties build = buildProperties.getIfAvailable();
        model.addAttribute("buildVersion", build != null && build.getVersion() != null
            ? build.getVersion() : "확인할 수 없음");
        model.addAttribute("buildTime", build != null && build.getTime() != null
            ? build.getTime().toString() : "확인할 수 없음");
        return "index";
    }
}
