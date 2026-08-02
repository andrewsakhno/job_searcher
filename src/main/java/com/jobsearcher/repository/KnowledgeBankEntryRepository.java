package com.jobsearcher.repository;

import com.jobsearcher.model.KnowledgeBankEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** CRUD + lookups for {@link KnowledgeBankEntry}. */
public interface KnowledgeBankEntryRepository extends JpaRepository<KnowledgeBankEntry, Long> {

    /** Every entry, grouped for display/prompt-injection by project then skill. */
    List<KnowledgeBankEntry> findAllByOrderByProjectAscSkillAsc();

    /** The dialogue history for one vacancy, oldest first — backs the chat widget's "previous rounds" thread. */
    List<KnowledgeBankEntry> findByJobIdOrderByUpdatedAtAsc(String jobId);

    /**
     * Case-insensitive (project, skill, jobId) lookup — the upsert key so re-answering the same pair
     * for the same vacancy overwrites rather than duplicates, while different vacancies no longer
     * clobber each other's answer to the same (project, skill) pair.
     */
    Optional<KnowledgeBankEntry> findByProjectIgnoreCaseAndSkillIgnoreCaseAndJobId(String project, String skill, String jobId);

    /** Draft "preliminary diagnosis" rows awaiting a dialogue, oldest first — the widget's processing queue. */
    List<KnowledgeBankEntry> findByStatusOrderByCreatedAtAsc(String status);

    /** Same queue as {@link #findByStatusOrderByCreatedAtAsc}, widened to also pick up {@code IN_PROGRESS} (unfinished) chats. */
    List<KnowledgeBankEntry> findByStatusInOrderByCreatedAtAsc(List<String> statuses);

    /**
     * Every finalized fact — {@code status = 'CONFIRMED'} (the candidate explicitly confirmed it) or
     * {@code status IS NULL} (legacy rows predating this column) — for prompt injection. Deliberately a
     * positive inclusion rather than "anything that isn't {@code DRAFT}": only a row the candidate
     * actually vouched for may be fed to CV generation as ground truth, so every other status —
     * {@code DRAFT}, {@code SKIPPED}, and any value added later — is excluded by construction instead
     * of leaking in by default. Also why this is an explicit query rather than a derived
     * {@code findByStatus}: SQL treats {@code NULL = 'CONFIRMED'} as unknown, so a naive derived method
     * would silently drop every legacy null-status row.
     */
    @Query("SELECT e FROM KnowledgeBankEntry e WHERE e.status IS NULL OR e.status = :confirmed ORDER BY e.project ASC, e.skill ASC")
    List<KnowledgeBankEntry> findAllConfirmedOrderByProjectAscSkillAsc(@Param("confirmed") String confirmed);

    /** Every distinct skill value in the bank (any status), raw — case/whitespace dedup happens in {@code KnowledgeBankManager}. */
    @Query("SELECT DISTINCT e.skill FROM KnowledgeBankEntry e WHERE e.skill IS NOT NULL AND e.skill <> ''")
    List<String> findDistinctSkills();
}
