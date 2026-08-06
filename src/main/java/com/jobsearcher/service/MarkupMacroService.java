package com.jobsearcher.service;

import groovy.lang.Binding;
import groovy.lang.Closure;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovyCodeSource;
import groovy.lang.Script;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads candidate-authored Groovy "macro" scripts from {@code markup-macros/*.groovy} on the
 * classpath and runs one against a {@link com.jobsearcher.model.Markup}'s raw {@code text}, so a
 * Markup can be a template that varies on each resolve (word-shuffle, an LLM paraphrase call, ...)
 * instead of always resolving to the exact same stored string. A script sees two bound variables
 * &mdash; {@code text} (the Markup's stored text) and {@code llm} (a one-argument closure that
 * runs a prompt through the currently active {@link RateLimiterService#getEngine()} engine,
 * blocking the caller until it answers) &mdash; and its own last expression is the resolved value.
 * Compiled script classes are cached by macro name; a missing macro or a script that throws falls
 * back to the raw {@code text} unchanged rather than breaking the caller (extension autofill,
 * `/api/markup` listing, ...).
 */
@Service
public class MarkupMacroService {

    private static final Logger log = LoggerFactory.getLogger(MarkupMacroService.class);
    private static final String MACRO_DIR = "markup-macros/";
    private static final String MACRO_SUFFIX = ".groovy";

    private final RateLimiterService rateLimiterService;
    private final GroovyClassLoader classLoader = new GroovyClassLoader(getClass().getClassLoader());
    private final Map<String, Class<?>> compiledByName = new ConcurrentHashMap<>();

    public MarkupMacroService(RateLimiterService rateLimiterService) {
        this.rateLimiterService = rateLimiterService;
    }

    /** Macro names available for the Profile page's dropdown &mdash; every {@code *.groovy} file under {@code markup-macros/}, sans extension, alphabetical. */
    public List<String> listMacroNames() {
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:" + MACRO_DIR + "*" + MACRO_SUFFIX);
            return Arrays.stream(resources)
                    .map(Resource::getFilename)
                    .filter(Objects::nonNull)
                    .map(name -> name.substring(0, name.length() - MACRO_SUFFIX.length()))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            log.warn("Failed to list markup macros: {}", e.getMessage());
            return List.of();
        }
    }

    /** Runs {@code macroName}'s script against {@code text}; returns {@code text} unchanged if {@code macroName} is blank, unknown, or the script throws. */
    public String apply(String macroName, String text) {
        if (macroName == null || macroName.isBlank()) {
            return text;
        }
        try {
            Class<?> scriptClass = compiledByName.computeIfAbsent(macroName, this::compile);
            Script script = (Script) scriptClass.getDeclaredConstructor().newInstance();
            script.setBinding(bindingFor(text));
            Object result = script.run();
            return result != null ? result.toString() : text;
        } catch (Exception e) {
            log.warn("Markup macro '{}' failed, falling back to raw text: {}", macroName, e.getMessage());
            return text;
        }
    }

    private Binding bindingFor(String text) {
        Binding binding = new Binding();
        binding.setVariable("text", text);
        binding.setVariable("random", new Random());
        binding.setVariable("llm", new Closure<String>(this) {
            @Override
            public String call(Object... args) {
                String prompt = args.length > 0 ? String.valueOf(args[0]) : "";
                try {
                    return rateLimiterService.getEngine().submit(prompt);
                } catch (Exception e) {
                    throw new RuntimeException("llm() call failed inside markup macro: " + e.getMessage(), e);
                }
            }
        });
        return binding;
    }

    private Class<?> compile(String macroName) {
        Resource resource = new PathMatchingResourcePatternResolver()
                .getResource("classpath:" + MACRO_DIR + macroName + MACRO_SUFFIX);
        if (!resource.exists()) {
            throw new IllegalArgumentException("No such markup macro: " + macroName);
        }
        try (InputStream in = resource.getInputStream()) {
            String scriptText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return classLoader.parseClass(new GroovyCodeSource(scriptText, macroName + MACRO_SUFFIX, "/groovy/markup-macro"));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load markup macro " + macroName, e);
        }
    }
}
