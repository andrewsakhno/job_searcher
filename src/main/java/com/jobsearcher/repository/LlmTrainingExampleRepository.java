package com.jobsearcher.repository;

import com.jobsearcher.model.LlmTrainingExample;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * CRUD + lookups for {@link LlmTrainingExample}. Derived-query naming mirrors
 * {@code KnowledgeBankEntryRepository}/{@code JobApplicationEmailMatchRepository}.
 */
public interface LlmTrainingExampleRepository extends JpaRepository<LlmTrainingExample, Long> {

    /** Every captured example, newest first — backs the Retrain modal's list. */
    List<LlmTrainingExample> findAllByOrderByCreatedAtDesc();

    /** Examples in one lifecycle state, oldest first — used with {@code LABELED} to build the export dataset in capture order. */
    List<LlmTrainingExample> findByStatusOrderByCreatedAtAsc(String status);
}
