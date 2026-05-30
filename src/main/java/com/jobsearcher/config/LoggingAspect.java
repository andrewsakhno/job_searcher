package com.jobsearcher.config;

import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Arrays;
import java.util.Collection;
import java.util.Optional;

@Aspect
@Component
public class LoggingAspect {

    private static final Logger log = LoggerFactory.getLogger(LoggingAspect.class);

    @Around("within(com.jobsearcher.web..*) && (" +
            "@annotation(org.springframework.web.bind.annotation.GetMapping)    ||" +
            "@annotation(org.springframework.web.bind.annotation.PostMapping)   ||" +
            "@annotation(org.springframework.web.bind.annotation.PatchMapping)  ||" +
            "@annotation(org.springframework.web.bind.annotation.PutMapping)    ||" +
            "@annotation(org.springframework.web.bind.annotation.DeleteMapping))")
    public Object logController(ProceedingJoinPoint pjp) throws Throwable {
        String httpMethod = "?";
        String uri = "?";
        try {
            var attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                HttpServletRequest req = attrs.getRequest();
                httpMethod = req.getMethod();
                String path = req.getRequestURI();
                String qs = req.getQueryString();
                uri = (qs != null && !qs.isBlank())
                        ? path + "?" + (qs.length() > 120 ? qs.substring(0, 120) + "…" : qs)
                        : path;
            }
        } catch (Exception ignored) {}

        log.info("→ {} {}", httpMethod, uri);
        long start = System.currentTimeMillis();
        try {
            Object result = pjp.proceed();
            String path = uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri;
            log.info("← {} {} [OK] {}ms", httpMethod, path, System.currentTimeMillis() - start);
            return result;
        } catch (Throwable t) {
            String path = uri.contains("?") ? uri.substring(0, uri.indexOf('?')) : uri;
            log.warn("← {} {} [FAIL] {}: {}", httpMethod, path, t.getClass().getSimpleName(), t.getMessage());
            throw t;
        }
    }

    @Around("bean(*Repository) && !execution(* com.*..*RepositoryFactory*.*(..))")
    public Object logRepository(ProceedingJoinPoint pjp) throws Throwable {
        String methodName = pjp.getSignature().getName();
        if (isIgnoredMethod(methodName)) {
            return pjp.proceed();
        }

        String repoName = Arrays.stream(pjp.getTarget().getClass().getInterfaces())
                .filter(i -> i.getPackageName().startsWith("com.jobsearcher"))
                .map(Class::getSimpleName)
                .findFirst()
                .orElse(pjp.getTarget().getClass().getSimpleName());

        log.debug("[Repo] {}.{}", repoName, methodName);
        long start = System.currentTimeMillis();
        try {
            Object result = pjp.proceed();
            log.debug("[Repo] {}.{} → {} ({}ms)", repoName, methodName, describeResult(result), System.currentTimeMillis() - start);
            return result;
        } catch (Throwable t) {
            log.warn("[Repo] {}.{} FAILED: {}", repoName, methodName, t.getMessage());
            throw t;
        }
    }

    private static boolean isIgnoredMethod(String methodName) {
        return switch (methodName) {
            case "getObjectType", "getObjectClass", "toString", "hashCode", "equals", "isSingleton" -> true;
            default -> false;
        };
    }

    private static String describeResult(Object result) {
        if (result == null) return "null";
        if (result instanceof Page<?> p) return "Page(%d/%d)".formatted(p.getNumberOfElements(), p.getTotalElements());
        if (result instanceof Collection<?> c) return "List(%d)".formatted(c.size());
        if (result instanceof Optional<?> opt) return opt.isPresent() ? "present" : "empty";
        if (result instanceof Long l) return l.toString();
        if (result instanceof Boolean b) return b.toString();
        return result.getClass().getSimpleName();
    }
}
