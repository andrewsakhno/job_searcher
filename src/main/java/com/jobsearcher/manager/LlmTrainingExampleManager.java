package com.jobsearcher.manager;

import com.jobsearcher.model.LlmTrainingExample;
import com.jobsearcher.repository.LlmTrainingExampleRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Thin {@code @Transactional} wrapper around {@link LlmTrainingExampleRepository}, matching the
 * manager/repository convention used across this codebase (e.g. {@code KnowledgeBankManager}).
 * Owns the {@code CAPTURED → LABELED → EXPORTED} status transitions of a fine-tuning example.
 */
@Component
public class LlmTrainingExampleManager {

    private final LlmTrainingExampleRepository repository;

    public LlmTrainingExampleManager(LlmTrainingExampleRepository repository) {
        this.repository = repository;
    }

    /** Records a bad answer as a new {@code CAPTURED} example. No dedup — capturing the same vacancy twice is a deliberate user action (e.g. after a rescore produced a different bad answer). */
    @Transactional
    public LlmTrainingExample capture(String jobId, String prompt, String badProvider,
                                      String badModel, String badResponseRaw) {
        return repository.save(new LlmTrainingExample(jobId, prompt, badProvider, badModel,
                badResponseRaw, LlmTrainingExample.STATUS_CAPTURED, LocalDateTime.now()));
    }

    /** Every example, newest first — backs the Retrain modal's list. */
    @Transactional(readOnly = true)
    public List<LlmTrainingExample> findAll() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public Optional<LlmTrainingExample> findById(Long id) {
        return repository.findById(id);
    }

    /** Attaches the ideal answer and flips the row to {@code LABELED}. Returns empty if the id is unknown. */
    @Transactional
    public Optional<LlmTrainingExample> markLabeled(Long id, String idealProvider, String idealModel,
                                                    String idealResponseRaw) {
        return repository.findById(id).map(example -> {
            example.setIdealProvider(idealProvider);
            example.setIdealModel(idealModel);
            example.setIdealResponseRaw(idealResponseRaw);
            example.setStatus(LlmTrainingExample.STATUS_LABELED);
            example.setLabeledAt(LocalDateTime.now());
            return repository.save(example);
        });
    }

    /** Complete training pairs awaiting export, oldest first — {@code CAPTURED} rows are excluded because they have no completion side to train against. */
    @Transactional(readOnly = true)
    public List<LlmTrainingExample> findLabeled() {
        return repository.findByStatusOrderByCreatedAtAsc(LlmTrainingExample.STATUS_LABELED);
    }

    /** Flips rows to {@code EXPORTED} — called only after the training script exits 0, so a failed run leaves them {@code LABELED} and retryable. */
    @Transactional
    public void markExported(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        List<LlmTrainingExample> examples = repository.findAllById(ids);
        examples.forEach(example -> example.setStatus(LlmTrainingExample.STATUS_EXPORTED));
        repository.saveAll(examples);
    }
}
