package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;

@Service
public class TelegramNotificationService {

    private static final Logger log = LoggerFactory.getLogger(TelegramNotificationService.class);

    private final RestTemplate restTemplate;
    private final JobSearcherProperties properties;

    public TelegramNotificationService(RestTemplate restTemplate, JobSearcherProperties properties) {
        this.restTemplate = restTemplate;
        this.properties = properties;
    }

    public void sendJobNotification(JobPosting job) {
        String text = String.format(
                "<b>%s</b>\n" +
                "Company: %s\n" +
                "Location: %s\n" +
                "Salary: %s\n" +
                "<a href=\"%s\">View on %s</a>",
                escape(job.getTitle()),
                escape(job.getCompany()),
                escape(job.getLocationString()),
                job.getSalary() != null ? escape(job.getSalary()) : "not specified",
                job.getUrl(),
                escape(job.getSource())
        );
        sendText(text, "job '" + job.getTitle() + "'");
    }

    /** Plain-text/HTML alert not tied to a {@link JobPosting} — e.g. {@code DatabaseIntegrityCheckService}'s corruption alerts. */
    public void sendAlert(String text) {
        sendText(text, "alert");
    }

    private void sendText(String text, String logLabel) {
        String token = properties.getTelegram().getToken();
        String chatId = properties.getTelegram().getChatId();

        if (token.isBlank() || chatId.isBlank()) {
            log.debug("Telegram not configured, skipping notification for: {}", logLabel);
            return;
        }

        String url = "https://api.telegram.org/bot" + token + "/sendMessage";

        Map<String, Object> body = new HashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        body.put("parse_mode", "HTML");
        body.put("disable_web_page_preview", true);

        try {
            restTemplate.postForObject(url, body, String.class);
        } catch (Exception e) {
            log.error("Failed to send Telegram notification for {}: {}", logLabel, e.getMessage());
        }
    }

    private String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
