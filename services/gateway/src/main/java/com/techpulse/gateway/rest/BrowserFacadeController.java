package com.techpulse.gateway.rest;

import com.techpulse.gateway.browser.BrowserFacadeService;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.gateway.rest.dto.BrowserConfigResponse;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/browser")
public class BrowserFacadeController {
    private final BrowserFacadeService browserFacadeService;

    public BrowserFacadeController(BrowserFacadeService browserFacadeService) {
        this.browserFacadeService = browserFacadeService;
    }

    @GetMapping("/config")
    public BrowserConfigResponse config() {
        return browserFacadeService.getConfig();
    }

    @PostMapping("/annotate-page")
    public BrowserAnnotationResponse annotatePage(@RequestBody BrowserAnnotateRequest request) {
        return browserFacadeService.annotatePage(request);
    }

    @PostMapping("/events:batch")
    public BrowserEventsBatchResponse eventsBatch(@RequestBody BrowserEventsBatchRequest request) {
        return browserFacadeService.ingestEvents(request);
    }
}
