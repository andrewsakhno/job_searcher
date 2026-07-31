package com.jobsearcher.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/client-log")
public class ClientLogController {

    private static final Logger log = LoggerFactory.getLogger("com.jobsearcher.client");

    public record ClientLogDto(String method, String url, int status, String message, Long duration, String page) {}

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void log(@RequestBody ClientLogDto dto) {
        log.warn("[client] {} {} [{}] {}ms page={} message={}",
                dto.method(), dto.url(), dto.status(), dto.duration(), dto.page(), dto.message());
    }
}
