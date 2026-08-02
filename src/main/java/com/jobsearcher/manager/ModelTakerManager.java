package com.jobsearcher.manager;

import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMGeminiEngine;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Orders Gemini models weakest (cheapest) -> strongest (priciest), using the per-1M-token price
 * list in {@code gemini-model-pricing.properties} as a capability proxy — the reverse of the
 * heaviest-first cascade order {@code /llm-config} itself stores in {@link LLMGeminiEngine#MODELS_KEY}.
 */
@Service
public class ModelTakerManager {

    private static final String PRICING_RESOURCE = "gemini-model-pricing.properties";

    private final JsPropertyManager jsPropertyManager;
    private final Map<String, Double> pricePerModel;

    public ModelTakerManager(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
        this.pricePerModel = loadPricing();
    }

    /** The models currently selected on `/llm-config`'s Gemini tab, weakest (cheapest) -> strongest (priciest). */
    public List<String> weakestToStrongest() {
        List<String> selected = jsPropertyManager.findById(LLMGeminiEngine.MODELS_KEY)
                .map(JsProperty::getValue)
                .map(csv -> Arrays.stream(csv.split(",")).map(String::trim).filter(m -> !m.isEmpty()).toList())
                .orElse(List.of());
        return orderWeakestToStrongest(selected);
    }

    /** Same ordering, applied to an explicit model list rather than the saved `/llm-config` selection. */
    public List<String> orderWeakestToStrongest(List<String> models) {
        return models.stream()
                .sorted(Comparator.comparingDouble(this::priceOf))
                .collect(Collectors.toList());
    }

    /** Models absent from the pricing table (unknown/new releases) sort last, treated as the priciest. */
    private double priceOf(String model) {
        String bare = model.startsWith("models/") ? model.substring("models/".length()) : model;
        Double price = pricePerModel.get(bare);
        return price == null ? Double.MAX_VALUE : price;
    }

    private Map<String, Double> loadPricing() {
        Properties props = new Properties();
        try (InputStream in = new ClassPathResource(PRICING_RESOURCE).getInputStream()) {
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load " + PRICING_RESOURCE, e);
        }
        Map<String, Double> result = new HashMap<>();
        for (String key : props.stringPropertyNames()) {
            String[] parts = props.getProperty(key).split(",");
            result.put(key, Double.parseDouble(parts[0].trim()) + Double.parseDouble(parts[1].trim()));
        }
        return result;
    }
}
