package com.jobsearcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LlmTrainingExampleManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LlmTrainingExample;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The LoRA fine-tuning capture/label/export flow for the small local model (see
 * {@link com.jobsearcher.model.LlmTrainingExample}). Three steps, each driven manually from the
 * Retrain modal — nothing here runs on a schedule:
 *
 * <ol>
 *   <li>{@link #captureExample} — snapshots a vacancy's last bad CV-match answer off its
 *       {@code cv_match_last_*} columns into a {@code CAPTURED} example.</li>
 *   <li>{@link #requestIdealAnswer} — re-sends that same prompt to Gemini and stores its answer as the
 *       "ideal" completion, flipping the example to {@code LABELED}.</li>
 *   <li>{@link #startTraining} — serializes every {@code LABELED} pair to a JSONL temp file and
 *       hands it to an external training script.</li>
 * </ol>
 *
 * <p>Unlike the main scoring flow, the Gemini call in step 2 runs <em>synchronously on the request
 * thread</em> rather than riding {@link RateLimiterService}'s persisted queue. This is a manual
 * admin-scale action (one vacancy at a time, never a batch), so the queue's durability/dedup buys
 * nothing while its polling round-trip costs the UI a lot of complexity. Gemini's rate-limit interval
 * is still respected — {@link LLMAbstractEngine} enforces it internally on the model's own lane, so
 * the direct call waits out the same interval a queued one would.
 *
 * <p>Step 3 is the opposite: a training run lasts tens of minutes, far longer than any request should,
 * so {@link #startTraining} only validates and launches, then hands the wait to a background worker
 * and returns. The run's live state lives in {@link #currentRun} on this singleton — not in the
 * request — so it survives the caller closing the modal or reloading the page, and the UI follows it
 * by polling {@link #getStatus}. Exactly one run at a time; a second start while one is active is
 * rejected rather than queued.
 */
@Service
public class RetrainService {

    private static final Logger log = LoggerFactory.getLogger(RetrainService.class);

    /** `js_properties` key: absolute path of the external training script. Blank disables {@link #startTraining} entirely (nothing is run, nothing is marked exported). */
    public static final String SCRIPT_PATH_KEY = "retrain_script_path";
    /** `js_properties` key: directory the training script writes its adapter/output to (`--output`). */
    public static final String OUTPUT_PATH_KEY = "retrain_output_path";
    public static final String DEFAULT_OUTPUT_PATH = "./retrain-output";

    /** Local fine-tuning is measured in tens of minutes, not seconds — but the process must never hang the worker forever, so it is destroyed past this. */
    private static final long TRAINING_TIMEOUT_MINUTES = 30;

    /** {@code exitCode} reported when the script was never actually launched (misconfigured, nothing to export, timed out) — a real process exit code is always ≥ 0. */
    public static final int EXIT_CODE_NOT_RUN = -1;

    private final JobPostingManager jobPostingManager;
    private final LlmTrainingExampleManager exampleManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * The one training run this bean knows about: the active one, or the last finished one (kept
     * inspectable until the next start). {@code null} until the first run of the process' lifetime.
     */
    private final AtomicReference<TrainingRunState> currentRun = new AtomicReference<>();

    /** Daemon single-thread worker so a run outlives the request that started it; same shape as {@link RateLimiterService}'s lane executor. */
    private final ExecutorService trainingWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "retrain-worker");
        t.setDaemon(true);
        return t;
    });

    /**
     * Immutable snapshot of one training run. The stdout/stderr files are the ones the process is
     * still writing to while {@code running}, so reading them mid-run yields whatever has been
     * flushed so far — that is exactly the live view the modal shows.
     */
    private record TrainingRunState(boolean running, Instant startedAt, Instant finishedAt,
                                    Path stdoutFile, Path stderrFile, Integer exitCode,
                                    String error, int exampleCount) {

        TrainingRunState finished(Integer exitCode, String error) {
            return new TrainingRunState(false, startedAt, Instant.now(), stdoutFile, stderrFile,
                    exitCode, error, exampleCount);
        }
    }

    public RetrainService(JobPostingManager jobPostingManager,
                          LlmTrainingExampleManager exampleManager,
                          JsPropertyManager jsPropertyManager,
                          RateLimiterService rateLimiterService) {
        this.jobPostingManager = jobPostingManager;
        this.exampleManager = exampleManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
    }

    /**
     * Snapshots the vacancy's most recent CV-match prompt/answer into a new {@code CAPTURED} example.
     *
     * @return empty if the vacancy doesn't exist, or has never been scored (no
     *         {@code cv_match_last_raw_response}) — there is nothing to learn from in that case.
     */
    public Optional<LlmTrainingExample> captureExample(String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
        if (job == null) return Optional.empty();

        String rawResponse = job.getCvMatchLastRawResponse();
        if (rawResponse == null || rawResponse.isBlank()) return Optional.empty();

        LlmTrainingExample example = exampleManager.capture(jobId, job.getCvMatchLastPrompt(),
                job.getCvMatchLastProvider(), job.getCvMatchLastModel(), rawResponse);
        log.info("Retrain: captured example id={} for jobId={} ({}/{})",
                example.getId(), jobId, example.getBadProvider(), example.getBadModel());
        return Optional.of(example);
    }

    public List<LlmTrainingExample> findAll() {
        return exampleManager.findAll();
    }

    public Optional<LlmTrainingExample> findById(Long id) {
        return exampleManager.findById(id);
    }

    /**
     * Re-asks the example's own stored prompt of Gemini and records the answer as the ideal
     * completion. Always Gemini regardless of {@code llm_active_provider} — the whole point is to
     * label with a stronger model than the one being fine-tuned.
     *
     * @return empty if the id is unknown.
     * @throws IllegalStateException if Gemini isn't configured, or the example has no stored prompt.
     * @throws Exception propagated from the Gemini call (quota, network, cascade exhaustion).
     */
    public Optional<LlmTrainingExample> requestIdealAnswer(Long exampleId) throws Exception {
        LlmTrainingExample example = exampleManager.findById(exampleId).orElse(null);
        if (example == null) return Optional.empty();

        String prompt = example.getPrompt();
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalStateException("Example " + exampleId + " has no stored prompt to re-send");
        }

        LLMAbstractEngine gemini = rateLimiterService.getEngine(LlmProvider.GEMINI);
        if (!gemini.isConfigured()) {
            throw new IllegalStateException("GEMINI is not configured on /llm-config");
        }

        // Blank preferred model => the cascade's default heaviest-first start, i.e. the best model
        // configured — appropriate for producing a reference answer worth training against.
        LLMAbstractEngine.LlmAnswer answer = gemini.submitFromWithModel(prompt, "");
        log.info("Retrain: ideal answer for example id={} produced by {}/{}",
                exampleId, gemini.getProviderId(), answer.model());
        return exampleManager.markLabeled(exampleId, gemini.getProviderId().name(),
                answer.model(), answer.text());
    }

    /**
     * Writes every {@code LABELED} pair as JSONL ({@code {"prompt":…,"completion":…}}, one per line)
     * to a temp file and launches the configured training script over it:
     * {@code <script> --dataset <jsonl> --base-model <model> --output <dir>}.
     *
     * <p>Returns as soon as the process is spawned — the wait, timeout and {@code EXPORTED} bookkeeping
     * run on {@link #trainingWorker}, and the caller follows the run via {@link #getStatus}. Rows are
     * flipped to {@code EXPORTED} only on exit code 0, so a failed or timed-out run leaves them
     * {@code LABELED} and simply retryable rather than silently consumed.
     *
     * @return {@code {started: true, exampleCount}} once launched; on a pre-flight failure (nothing
     *         labeled, blank script path, unwritable dataset) the run never starts and the old
     *         {@code {exitCode: -1, error, …}} shape is returned instead.
     * @throws IllegalStateException if a run is already in progress — starts are rejected, never queued.
     */
    public Map<String, Object> startTraining() {
        List<LlmTrainingExample> labeled = exampleManager.findLabeled();
        if (labeled.isEmpty()) {
            return notRun("No labeled examples to export — request an ideal answer for at least one capture first", 0);
        }

        String scriptPath = getScriptPath();
        if (scriptPath.isBlank()) {
            return notRun("retrain_script_path is not configured", labeled.size());
        }

        // The script fine-tunes one base model, so a mixed-model batch is meaningless; the spec's
        // assumption is that captures are consistent. Take the first non-blank and warn on any others.
        String baseModel = labeled.stream()
                .map(LlmTrainingExample::getBadModel)
                .filter(m -> m != null && !m.isBlank())
                .findFirst().orElse("");
        if (baseModel.isBlank()) {
            return notRun("Labeled examples carry no bad_model to fine-tune against", labeled.size());
        }
        long distinct = labeled.stream()
                .map(LlmTrainingExample::getBadModel)
                .filter(m -> m != null && !m.isBlank())
                .distinct().count();
        if (distinct > 1) {
            log.warn("Retrain: labeled examples span {} different bad models; training against '{}'", distinct, baseModel);
        }

        Path dataset;
        try {
            dataset = writeDataset(labeled);
        } catch (IOException e) {
            log.warn("Retrain: could not write JSONL dataset: {}", e.getMessage());
            return notRun("Could not write dataset file: " + e.getMessage(), labeled.size());
        }

        String outputPath = getOutputPath();
        List<String> command = List.of(scriptPath,
                "--dataset", dataset.toAbsolutePath().toString(),
                "--base-model", baseModel,
                "--output", outputPath);
        log.info("Retrain: running training script: {}", String.join(" ", command));

        // Redirect to files rather than draining the pipes on a thread: a training run can emit far
        // more than the OS pipe buffer holds, and reading one stream at a time would deadlock the
        // moment the other filled up. They also double as the poll-able live output.
        Path stdoutFile;
        Path stderrFile;
        try {
            stdoutFile = Files.createTempFile("retrain-stdout-", ".log");
            stderrFile = Files.createTempFile("retrain-stderr-", ".log");
        } catch (IOException e) {
            return notRun("Could not create log files: " + e.getMessage(), labeled.size());
        }

        TrainingRunState previous = currentRun.get();
        TrainingRunState launching = new TrainingRunState(true, Instant.now(), null,
                stdoutFile, stderrFile, null, null, labeled.size());
        // CAS rather than a plain set: two near-simultaneous starts must not both spawn a process.
        if ((previous != null && previous.running()) || !currentRun.compareAndSet(previous, launching)) {
            deleteQuietly(stdoutFile);
            deleteQuietly(stderrFile);
            throw new IllegalStateException("Training is already running");
        }
        // The previous run's logs stay readable until a new run replaces them, so the result of the
        // last run survives arbitrarily late polling instead of vanishing the moment it finished.
        if (previous != null) {
            deleteQuietly(previous.stdoutFile());
            deleteQuietly(previous.stderrFile());
        }

        Process process;
        try {
            process = new ProcessBuilder(command)
                    .redirectOutput(stdoutFile.toFile())
                    .redirectError(stderrFile.toFile())
                    .start();
        } catch (IOException e) {
            log.warn("Retrain: could not start training script '{}': {}", scriptPath, e.getMessage());
            String error = "Could not start training script: " + e.getMessage();
            currentRun.set(launching.finished(EXIT_CODE_NOT_RUN, error));
            return notRun(error, labeled.size());
        }

        trainingWorker.submit(() -> awaitCompletion(process, launching, labeled));

        Map<String, Object> started = new LinkedHashMap<>();
        started.put("started", true);
        started.put("exampleCount", labeled.size());
        return started;
    }

    /** Runs on {@link #trainingWorker}: waits the run out and publishes its outcome into {@link #currentRun}. */
    private void awaitCompletion(Process process, TrainingRunState state, List<LlmTrainingExample> labeled) {
        try {
            if (!process.waitFor(TRAINING_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                log.warn("Retrain: training script timed out after {} minutes", TRAINING_TIMEOUT_MINUTES);
                currentRun.set(state.finished(EXIT_CODE_NOT_RUN,
                        "Training script timed out after " + TRAINING_TIMEOUT_MINUTES + " minutes"));
                return;
            }

            int exitCode = process.exitValue();
            if (exitCode == 0) {
                exampleManager.markExported(labeled.stream().map(LlmTrainingExample::getId).toList());
                log.info("Retrain: training script succeeded; marked {} example(s) EXPORTED", labeled.size());
            } else {
                log.warn("Retrain: training script exited {}; examples left LABELED for retry", exitCode);
            }
            currentRun.set(state.finished(exitCode, null));

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            currentRun.set(state.finished(EXIT_CODE_NOT_RUN, "Interrupted while waiting for the training script"));
        }
    }

    /**
     * Live state of the current (or last finished) run — the Retrain modal's poll target.
     *
     * @return {@code {running: false}} alone when no run has been started since boot; otherwise
     *         {@code {running, startedAt, finishedAt, exitCode, error, exampleCount, stdout, stderr}},
     *         where {@code stdout}/{@code stderr} are the script's output so far.
     */
    public Map<String, Object> getStatus() {
        Map<String, Object> map = new LinkedHashMap<>();
        TrainingRunState state = currentRun.get();
        if (state == null) {
            map.put("running", false);
            return map;
        }
        map.put("running", state.running());
        map.put("startedAt", state.startedAt() == null ? null : state.startedAt().toString());
        map.put("finishedAt", state.finishedAt() == null ? null : state.finishedAt().toString());
        map.put("exitCode", state.exitCode());
        map.put("error", state.error());
        map.put("exampleCount", state.exampleCount());
        map.put("stdout", readOrEmpty(state.stdoutFile()));
        map.put("stderr", readOrEmpty(state.stderrFile()));
        return map;
    }

    /** One JSON object per line: {@code {"prompt": <example prompt>, "completion": <ideal answer>}}. */
    private Path writeDataset(List<LlmTrainingExample> labeled) throws IOException {
        List<String> lines = new ArrayList<>();
        for (LlmTrainingExample example : labeled) {
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("prompt", example.getPrompt() == null ? "" : example.getPrompt());
            pair.put("completion", example.getIdealResponseRaw() == null ? "" : example.getIdealResponseRaw());
            lines.add(objectMapper.writeValueAsString(pair));
        }
        Path dataset = Files.createTempFile("retrain-dataset-", ".jsonl");
        Files.write(dataset, lines, StandardCharsets.UTF_8);
        return dataset;
    }

    public String getScriptPath() {
        return jsPropertyManager.findById(SCRIPT_PATH_KEY).map(JsProperty::getValue).orElse("").trim();
    }

    /** Falls back to {@link #DEFAULT_OUTPUT_PATH} when unset/blank, so the script always receives an `--output` value. */
    public String getOutputPath() {
        String stored = jsPropertyManager.findById(OUTPUT_PATH_KEY).map(JsProperty::getValue).orElse("").trim();
        return stored.isBlank() ? DEFAULT_OUTPUT_PATH : stored;
    }

    public void saveConfig(String scriptPath, String outputPath) {
        jsPropertyManager.save(new JsProperty(SCRIPT_PATH_KEY, scriptPath == null ? "" : scriptPath.trim()));
        jsPropertyManager.save(new JsProperty(OUTPUT_PATH_KEY, outputPath == null ? "" : outputPath.trim()));
    }

    private Map<String, Object> result(int exitCode, String stdout, String stderr, int exampleCount) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("exitCode", exitCode);
        map.put("stdout", stdout);
        map.put("stderr", stderr);
        map.put("exampleCount", exampleCount);
        return map;
    }

    private Map<String, Object> notRun(String error, int exampleCount) {
        Map<String, Object> map = result(EXIT_CODE_NOT_RUN, "", "", exampleCount);
        map.put("error", error);
        return map;
    }

    private String readOrEmpty(Path path) {
        if (path == null) return "";
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.debug("Retrain: could not delete temp file {}: {}", path, e.getMessage());
        }
    }
}
