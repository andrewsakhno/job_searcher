package com.jobsearcher.config;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

@Configuration
public class RestTemplateConfig {

    // Without explicit timeouts a stalled TCP connection (e.g. to Gemini or a scraper site) blocks
    // its caller thread forever. This matters most for CvMatchService's single-threaded queue
    // worker, which drains cv_match_queue serially through this bean's synchronous HTTP calls — one
    // stuck request backs up the entire queue with no way to recover short of a restart.
    @Bean
    public RestTemplate restTemplate(RestTemplateBuilder builder) {
        return builder
            .setConnectTimeout(Duration.ofSeconds(10))
            .setReadTimeout(Duration.ofSeconds(60))
            .build();
    }
}
