package com.jobsearcher.service;

import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.List;

/** Shared fixtures for CV render/generation tests. */
final class CvTestDocuments {

    private CvTestDocuments() {}

    static CvDocument complete() {
        return new CvDocument(
                "Andrei Sakhno",
                "Senior Java Engineer",
                "andrei@example.com | +48 000 000 000",
                "Backend engineer with over ten years of experience building distributed Java and Spring systems.",
                null,
                List.of(new CvDocument.SkillGroup("Backend", "Java 21, Spring Boot, PostgreSQL, Kafka, Docker")),
                List.of(new CvDocument.Experience("2020 - 2026", "Acme Corp", null, "Lead Developer",
                        List.of("Designed and shipped an event-driven billing platform processing millions of events daily.",
                                "Mentored a team of six engineers and introduced contract testing across services."),
                        "Java, Spring, Kafka")),
                List.of("MSc Computer Science"),
                "Java Developer");
    }

    static CvDocument nameOnly() {
        return new CvDocument("Andrei Sakhno", null, null, null, null, null, null, null, null);
    }

    static CvRenderService renderService() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return new CvRenderService(engine);
    }
}
