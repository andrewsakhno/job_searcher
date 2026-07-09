package com.jobsearcher.config;

import org.apache.catalina.connector.Connector;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TomcatSyncConnectorConfig {

    private final JobSearcherProperties properties;

    public TomcatSyncConnectorConfig(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> syncConnectorCustomizer() {
        return factory -> {
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(properties.getSync().getPort());
            factory.addAdditionalTomcatConnectors(connector);
        };
    }
}
