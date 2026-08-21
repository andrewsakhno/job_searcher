package com.jobsearcher.service;

import com.jobsearcher.service.llm.LLMAbstractEngine;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Manual dev tool, not a CI check: embeds a small hand-labeled set of skill-name pairs via whichever
 * provider is active on {@code /llm-config}, sweeps {@link VectorMatchService#THRESHOLD_KEY} candidate
 * values, and logs precision/recall/F1 per threshold so a human can pick a value to set via the
 * generic {@code js_properties} editor. Needs a live, configured embedding provider and DB (pgvector
 * cache), so it's {@link Disabled} by default — run it manually from the IDE.
 */
@SpringBootTest
@Disabled("Manual calibration tool - needs a live, configured embedding provider; run from the IDE")
class VectorMatchThresholdCalibrationTest {

    private static final Logger log = LoggerFactory.getLogger(VectorMatchThresholdCalibrationTest.class);

    private record LabeledPair(String a, String b, boolean expectedMatch) {}

    /** True synonyms not already covered by {@link VectorMatchService#DEFAULT_ALIASES}, plus related-but-distinct hard negatives. */
    private static final List<LabeledPair> PAIRS = List.of(
            new LabeledPair("Node.js", "NodeJS", true),
            new LabeledPair("React", "ReactJS", true),
            new LabeledPair("Kafka Streams", "Apache Kafka", true),
            new LabeledPair("Postgres", "PostgreSQL", true),
            new LabeledPair("CSS", "CSS3", true),
            new LabeledPair("Golang", "Go", true),
            new LabeledPair("REST API", "RESTful services", true),
            new LabeledPair("Unit Testing", "Test Driven Development", true),
            new LabeledPair("CI/CD Pipelines", "Continuous Integration", true),
            new LabeledPair("Spring Boot", "Spring Framework", true),
            new LabeledPair("Java", "JavaScript", false),
            new LabeledPair("SQL", "NoSQL", false),
            new LabeledPair("Docker", "Kubernetes", false),
            new LabeledPair("C", "C++", false),
            new LabeledPair("React", "Angular", false),
            new LabeledPair("Frontend Development", "Backend Development", false),
            new LabeledPair("Machine Learning", "Manual Testing", false),
            new LabeledPair("Python", "PyTorch", false),
            new LabeledPair("Agile", "Scrum Master", false),
            new LabeledPair("AWS", "Azure", false)
    );

    private static final double[] THRESHOLDS = {0.10, 0.15, 0.20, 0.25, 0.30, 0.35, 0.40, 0.45, 0.50, 0.55, 0.60, 0.65, 0.70, 0.75, 0.80, 0.85, 0.90};

    @Autowired
    private SkillEmbeddingService skillEmbeddingService;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Test
    void sweepThresholds() {
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        assumeTrue(engine.isConfigured(), "No embedding provider configured on /llm-config - nothing to calibrate against");

        Set<String> allTerms = new LinkedHashSet<>();
        PAIRS.forEach(p -> {
            allTerms.add(p.a());
            allTerms.add(p.b());
        });
        Map<String, float[]> embeddings = skillEmbeddingService.embedAll(engine, allTerms);

        record Distance(LabeledPair pair, double distance) {}
        List<Distance> distances = PAIRS.stream()
                .map(p -> new Distance(p, cosineDistance(
                        embeddings.get(SkillEmbeddingService.normalize(p.a())),
                        embeddings.get(SkillEmbeddingService.normalize(p.b())))))
                .toList();

        log.info("provider={} pairs={}", engine.getProviderId(), distances.size());
        distances.forEach(d -> log.info("  distance={} expectedMatch={} [{} / {}]",
                String.format("%.3f", d.distance()), d.pair().expectedMatch(), d.pair().a(), d.pair().b()));

        double bestF1 = -1;
        double bestThreshold = VectorMatchService.DEFAULT_THRESHOLD;
        for (double threshold : THRESHOLDS) {
            int tp = 0, fp = 0, fn = 0, tn = 0;
            for (Distance d : distances) {
                boolean predictedMatch = d.distance() <= threshold;
                if (predictedMatch && d.pair().expectedMatch()) tp++;
                else if (predictedMatch) fp++;
                else if (d.pair().expectedMatch()) fn++;
                else tn++;
            }
            double precision = (tp + fp) == 0 ? 0 : (double) tp / (tp + fp);
            double recall = (tp + fn) == 0 ? 0 : (double) tp / (tp + fn);
            double f1 = (precision + recall) == 0 ? 0 : 2 * precision * recall / (precision + recall);
            log.info("threshold={} precision={} recall={} f1={} (tp={} fp={} fn={} tn={})",
                    String.format("%.2f", threshold), String.format("%.2f", precision),
                    String.format("%.2f", recall), String.format("%.2f", f1), tp, fp, fn, tn);
            if (f1 > bestF1) {
                bestF1 = f1;
                bestThreshold = threshold;
            }
        }
        log.info("Best threshold by F1: {} (f1={})", bestThreshold, bestF1);
    }

    private static double cosineDistance(float[] a, float[] b) {
        if (a == null || b == null) return 2.0;
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) return 2.0;
        return 1 - (dot / (Math.sqrt(normA) * Math.sqrt(normB)));
    }
}
