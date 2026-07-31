package com.jobsearcher.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// HIGHEST_PRECEDENCE puts this outermost in the filter chain, so it observes the whole
// response pipeline (status set after the controller returns, errors thrown downstream of
// DispatcherServlet) that LoggingAspect — which only wraps the controller method body — cannot see.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (!uri.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        String method = request.getMethod();
        long start = System.currentTimeMillis();
        try {
            chain.doFilter(request, response);
            long elapsed = System.currentTimeMillis() - start;
            int status = response.getStatus();
            if (status < 400) {
                log.debug("⇐ {} {} [{}] {}ms", method, uri, status, elapsed);
            } else {
                log.warn("⇐ {} {} [{}] {}ms", method, uri, status, elapsed);
            }
        } catch (Throwable t) {
            long elapsed = System.currentTimeMillis() - start;
            log.warn("⇐ {} {} [EX] {}ms {}: {}", method, uri, elapsed, t.getClass().getSimpleName(), t.getMessage());
            throw t;
        }
    }
}
